// Tests whether a live stream really plays, and builds the "dead channels" list the app downloads.
// Used by check-streams.mjs (run by the scheduled GitHub workflow). Node 20+, no dependencies.
import { readFile } from 'node:fs/promises';

// Keep in sync with ChannelPolicy.kt in the app: viewers here watch these four countries; from every other country only sports.
export const COUNTRIES = ['BD', 'IN', 'US', 'PK'];
export const SPORTS = 'sports';
export const MAGIC = 'OPENTV-STREAM-STATUS 1';

const UA = 'Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36';
const MAX_PLAYLIST_BYTES = 512 * 1024;

/** Result of one stream: alive (works), restricted (the server answered "not for you": geo / login, cannot tell) or dead. */
const alive = (reason = 'ok') => ({ status: 'alive', reason });
const dead = reason => ({ status: 'dead', reason });
const restricted = reason => ({ status: 'restricted', reason });

async function readLimited(res, maxBytes) {
  const reader = res.body?.getReader?.();
  if (!reader) return new Uint8Array(0);
  const chunks = [];
  let total = 0;
  try {
    while (total < maxBytes) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value);
      total += value.length;
    }
  } finally {
    try { await reader.cancel(); } catch { /* already closed */ }
  }
  const out = new Uint8Array(total);
  let at = 0;
  for (const c of chunks) { out.set(c, at); at += c.length; }
  return out;
}

async function request(url, { timeoutMs, maxBytes, range }) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: ctl.signal,
      redirect: 'follow',
      headers: { 'user-agent': UA, accept: '*/*', ...(range ? { range: 'bytes=0-2047' } : {}) },
    });
    const body = res.ok || res.status === 206 ? await readLimited(res, maxBytes) : new Uint8Array(0);
    if (!(res.ok || res.status === 206)) { try { await res.body?.cancel(); } catch { /* ignore */ } }
    return { status: res.status, type: (res.headers.get('content-type') || '').toLowerCase(), body, url: res.url || url };
  } finally {
    clearTimeout(timer);
  }
}

function textOf(bytes) {
  return new TextDecoder('utf-8', { fatal: false }).decode(bytes).replace(/^\uFEFF/, '');
}

/** Lines of a playlist that are addresses (not tags). */
function uris(text) {
  return text.split(/\r?\n/).map(l => l.trim()).filter(l => l && !l.startsWith('#'));
}

function httpVerdict(status) {
  if (status === 401 || status === 403 || status === 451) return restricted(`http ${status}`);
  return dead(`http ${status}`);
}

async function checkPlaylistOrMedia(url, opts, depth) {
  const res = await request(url, { timeoutMs: opts.timeoutMs, maxBytes: MAX_PLAYLIST_BYTES });
  if (res.status < 200 || res.status >= 300) return httpVerdict(res.status);
  if (res.body.length === 0) return dead('empty answer');
  const text = textOf(res.body);
  if (!text.trimStart().startsWith('#EXTM3U')) {
    if (res.type.includes('html') || /^\s*<(!doctype|html)/i.test(text)) return dead('web page, not a stream');
    if (res.type.includes('mpegurl')) return dead('broken playlist');
    // not a playlist: a plain stream (mpeg-ts, mp4, audio ...) that sends data
    return alive('direct stream');
  }
  const lines = text.split(/\r?\n/).map(l => l.trim());
  if (lines.some(l => l.startsWith('#EXT-X-STREAM-INF'))) {
    if (depth >= 2) return dead('playlist loop');
    const variant = uris(text)[0];
    if (!variant) return dead('master playlist without variants');
    return checkPlaylistOrMedia(new URL(variant, res.url).href, opts, depth + 1);
  }
  const segments = uris(text);
  if (segments.length === 0) return dead('playlist without segments');
  // the last segment is at the live edge: the one a viewer would get next
  const seg = await request(new URL(segments[segments.length - 1], res.url).href, {
    timeoutMs: opts.timeoutMs, maxBytes: 2048, range: true,
  });
  if (seg.status >= 200 && seg.status < 300) return seg.body.length > 0 ? alive() : dead('empty segment');
  return httpVerdict(seg.status);
}

/**
 * Probe one stream address. Network errors and timeouts are tried [retries] more times (a server may just be busy);
 * "not found" and the like are final at once.
 */
export async function probeStream(url, { timeoutMs = 12000, retries = 1, retryDelayMs = 1500 } = {}) {
  let last = dead('no answer');
  for (let attempt = 0; attempt <= retries; attempt++) {
    try {
      const verdict = await checkPlaylistOrMedia(url, { timeoutMs }, 0);
      const transient = verdict.status === 'dead' && /^http 5\d\d$/.test(verdict.reason);
      if (!transient || attempt === retries) return verdict;
      last = verdict;
    } catch (e) {
      last = dead(e?.name === 'AbortError' ? 'timeout' : `network: ${e?.cause?.code || e?.message || e}`);
    }
    if (attempt < retries) await new Promise(r => setTimeout(r, retryDelayMs));
  }
  return last;
}

/** A channel works if any of its streams does (or at least answers "restricted": we cannot say it is dead). */
export async function probeChannel(channel, opts = {}) {
  const streams = (channel.streams || []).slice(0, opts.maxStreams ?? 4);
  if (streams.length === 0) return dead('no streams');
  let sawRestricted = false;
  let reason = 'no stream works';
  for (const s of streams) {
    const v = await probeStream(s.u ?? s.url, opts);
    if (v.status === 'alive') return v;
    if (v.status === 'restricted') sawRestricted = true;
    reason = v.reason;
  }
  return sawRestricted ? restricted(reason) : dead(reason);
}

/**
 * Probe [channels] with [concurrency] at a time. After [deadlineMs] (a time stamp) nobody new is started: the rest
 * come back with status 'unchecked' (they are NOT hidden). Returns Map id -> verdict.
 */
export async function probeAll(channels, { concurrency = 48, deadlineMs = Infinity, probe = probeChannel, onProgress, ...opts } = {}) {
  const results = new Map();
  let next = 0;
  let done = 0;
  async function worker() {
    while (next < channels.length) {
      const ch = channels[next++];
      if (Date.now() > deadlineMs) { results.set(ch.id, { status: 'unchecked', reason: 'out of time' }); continue; }
      results.set(ch.id, await probe(ch, opts));
      if (onProgress && ++done % 200 === 0) onProgress(done, channels.length);
    }
  }
  await Promise.all(Array.from({ length: Math.max(1, concurrency) }, worker));
  return results;
}

/**
 * The channels the app offers, with their streams: every channel of the four countries, plus the sports channels of the
 * other countries. [dataDir] is the folder build-data.mjs writes (site/data).
 */
export async function loadOffered(dataDir, read = p => readFile(p, 'utf8')) {
  const json = async rel => JSON.parse(await read(`${dataDir}/${rel}`));
  const out = new Map();
  for (const cc of COUNTRIES) {
    let list = [];
    try { list = await json(`${cc}.json`); } catch { /* a country without data */ }
    for (const c of list) out.set(c.id, { id: c.id, name: c.n, cc, streams: (c.s || []).map(s => ({ u: s.u })) });
  }
  let sports = [];
  try { sports = await json(`g/${SPORTS}.json`); } catch { /* no sports list */ }
  const wanted = new Map(); // other country -> ids of its sports channels
  for (const r of sports) {
    if (COUNTRIES.includes(r.cc) || out.has(r.id)) continue;
    (wanted.get(r.cc) ?? wanted.set(r.cc, new Set()).get(r.cc)).add(r.id);
  }
  for (const [cc, ids] of wanted) {
    let list = [];
    try { list = await json(`${cc}.json`); } catch { continue; }
    for (const c of list) if (ids.has(c.id)) out.set(c.id, { id: c.id, name: c.n, cc, streams: (c.s || []).map(s => ({ u: s.u })) });
  }
  return [...out.values()];
}

/** The text file the app downloads (see StreamStatus in ChannelCatalog.kt). */
export function formatStatus({ generated, checked, deadIds }) {
  const ids = [...new Set(deadIds)].sort();
  return [MAGIC, `generated=${generated}`, `checked=${checked}`, `dead=${ids.length}`, '---', ...ids, ''].join('\n');
}
