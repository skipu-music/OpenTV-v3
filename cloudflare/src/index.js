// OpenTV recorder on Cloudflare Workers: the front door. It checks the access code, passes requests on to the Hub
// and sends files. The protocol is the one in server/README.md.

import { ApiError, fileName, isOwner, mimeOf, parsePlan, parseRange, parseSchedule, setting } from './rules.js';

export { Hub } from './hub.js';
export { Shard } from './shard.js';

const MAX_BODY = 64 * 1024;
const SLICE = 32 * 1024 * 1024; // how much one Shard sends per request
const ID = '([A-Za-z0-9_-]{16,64})';
const R_JOB = new RegExp(`^/jobs/${ID}$`);
const R_ACTION = new RegExp(`^/jobs/${ID}/(stop|pause|resume)$`);
const R_FILE = new RegExp(`^/jobs/${ID}/file$`);
const R_SCHEDULE = new RegExp(`^/schedules/${ID}$`);
const R_SCHEDULE_ACTION = new RegExp(`^/schedules/${ID}/(on|off|take)$`);
const QUALITIES = new Set(['SAME', 'BEST', 'SAVER']);

const failures = new Map(); // wrong codes per address (kept in memory: a brake, not a wall)

export default {
  async fetch(request, env, ctx) {
    try {
      return await handle(request, env, ctx);
    } catch (e) {
      if (e instanceof ApiError) return error(e.status, e.code, e.detail);
      console.log(`request error (${e?.name})`); // never the address: it can hold a stream's token
      return error(500, 'internal');
    }
  },
};

function json(status, body, extra) {
  if (status === 204) return new Response(null, { status, headers: { 'Cache-Control': 'no-store' } });
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', ...extra },
  });
}

const error = (status, code, detail, extra) => json(status, detail ? { error: code, detail } : { error: code }, extra);

async function sameSecret(a, b) {
  const hash = (v) => crypto.subtle.digest('SHA-256', new TextEncoder().encode(v));
  return crypto.subtle.timingSafeEqual(await hash(a), await hash(b));
}

async function checkAccess(request, env) {
  const code = (env.ACCESS_CODE || '').trim();
  if (code.length < 16) throw new ApiError(500, 'not_configured', 'ACCESS_CODE is missing or shorter than 16 characters');
  const ip = request.headers.get('CF-Connecting-IP') || 'unknown';
  const now = Date.now();
  const recent = (failures.get(ip) || []).filter((t) => now - t < 60_000);
  if (recent.length >= 10) {
    return error(429, 'too_many_attempts', 'too many failed attempts; try again in a minute', { 'Retry-After': '60' });
  }
  const header = request.headers.get('Authorization') || '';
  if (header.slice(0, 7).toLowerCase() === 'bearer ' && (await sameSecret(header.slice(7).trim(), code))) return null;
  if (failures.size > 1000) failures.clear();
  failures.set(ip, [...recent, now]);
  return error(401, 'unauthorized', undefined, { 'WWW-Authenticate': 'Bearer' });
}

async function readJson(request, required) {
  const text = await request.text();
  if (text.length > MAX_BODY) throw new ApiError(400, 'bad_request', 'invalid or too large request body');
  if (!text.trim()) {
    if (required) throw new ApiError(400, 'bad_request', 'a JSON body is required');
    return {};
  }
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    throw new ApiError(400, 'bad_request', 'the body is not valid JSON');
  }
  if (!body || typeof body !== 'object' || Array.isArray(body)) throw new ApiError(400, 'bad_request', 'the body must be a JSON object');
  return body;
}

function jobRequest(body) {
  const { url } = body;
  const quality = body.quality ?? 'SAME';
  const height = body.height ?? 0;
  const name = body.name ?? '';
  const channelId = body.channelId ?? '';
  const bad = (detail) => new ApiError(400, 'bad_request', detail);
  if (typeof quality !== 'string' || !QUALITIES.has(quality.toUpperCase())) throw bad('quality must be SAME, BEST or SAVER');
  if (!Number.isSafeInteger(height) || height < 0) throw bad('height must be a non-negative integer');
  if (typeof name !== 'string' || typeof channelId !== 'string') throw bad('name and channelId must be strings');
  const plan = parsePlan(body);
  if (typeof url !== 'string' || !url || url.length > 4096) throw bad('url must be a non-empty string');
  if (/[\x00-\x20\x7f]/.test(url)) throw bad('url contains spaces or control characters');
  let parsed;
  try {
    parsed = new URL(url);
  } catch {
    throw bad('url is not valid');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') throw bad('only http and https addresses are allowed');
  return {
    url,
    quality: quality.toUpperCase(),
    height: Math.min(height, 10000),
    name: name.slice(0, 200),
    channelId: channelId.slice(0, 200),
    plan,
  };
}

async function handle(request, env, ctx) {
  const path = new URL(request.url).pathname.replace(/\/+$/, '') || '/';
  const method = request.method;
  if (path === '/ping' && (method === 'GET' || method === 'HEAD')) return new Response('ok');

  const refused = await checkAccess(request, env);
  if (refused) return refused;

  const hub = env.HUB.get(env.HUB.idFromName('hub'), { locationHint: 'apac' });
  const answer = ({ status, body }) => json(status, body);
  const only = (...allowed) => {
    if (!allowed.includes(method)) throw new ApiError(405, 'method_not_allowed');
  };

  if (path === '/info') {
    only('GET');
    return json(200, await hub.info());
  }
  if (path === '/jobs') {
    only('GET', 'POST');
    if (method === 'GET') return json(200, await hub.list());
    return answer(await hub.create(jobRequest(await readJson(request, true))));
  }
  if (path === '/schedules') {
    only('GET', 'POST');
    if (method === 'GET') return json(200, await hub.listSchedules());
    const body = await readJson(request, true);
    const { url, quality, height, name, channelId } = jobRequest({ ...body, stopAfterMs: 0, breaks: [] });
    // the channel's other addresses, tried in turn when the first gives nothing
    const spare = body.altUrls ?? [];
    if (!Array.isArray(spare) || spare.length > 3) throw new ApiError(400, 'bad_request', 'altUrls must be a list of at most 3 addresses');
    const altUrls = spare.map((address) => jobRequest({ url: address }).url);
    return answer(await hub.createSchedule({ url, altUrls, quality, height, name, channelId, ...parseSchedule(body) }));
  }
  let m = R_SCHEDULE.exec(path);
  if (m) {
    only('DELETE');
    return answer(await hub.removeSchedule(m[1]));
  }
  m = R_SCHEDULE_ACTION.exec(path);
  if (m) {
    only('POST');
    const [, id, action] = m;
    if (action !== 'take') return answer(await hub.enableSchedule(id, action === 'on'));
    const { owner } = await readJson(request, true);
    if (!isOwner(owner)) throw new ApiError(400, 'bad_request', 'owner is missing');
    return answer(await hub.takeSchedule(id, owner));
  }
  m = R_FILE.exec(path);
  if (m) {
    only('GET', 'HEAD');
    return sendFile(request, env, ctx, hub, m[1]);
  }
  m = R_ACTION.exec(path);
  if (m) {
    only('POST');
    const [, id, action] = m;
    if (action !== 'stop') return answer(await hub.setPaused(id, action === 'pause'));
    const keep = (await readJson(request, false)).keepMs ?? null;
    if (keep !== null && (!Number.isSafeInteger(keep) || keep <= 0)) {
      throw new ApiError(400, 'bad_request', 'keepMs must be a positive integer or null');
    }
    return answer(await hub.stop(id, keep));
  }
  m = R_JOB.exec(path);
  if (m) {
    only('GET', 'DELETE');
    return answer(method === 'GET' ? await hub.get(m[1]) : await hub.remove(m[1]));
  }
  return error(404, 'not_found');
}

async function sendFile(request, env, ctx, hub, id) {
  const { status, body } = await hub.file(id);
  if (status === 416) return error(416, 'range_not_satisfiable', undefined, { 'Content-Range': 'bytes */0' });
  if (status !== 200) return json(status, body);
  const { size, parts } = body;
  const asked = parseRange(request.headers.get('Range'), size);
  if (asked === 'unsatisfiable') return error(416, 'range_not_satisfiable', undefined, { 'Content-Range': `bytes */${size}` });

  let [start, end] = asked ?? [0, size - 1];
  // A long file goes out in several answers: the phone asks again from where the last one ended.
  const cap = setting(env, 'DOWNLOAD_CAP_BYTES', 64 * 1024 * 1024, 1);
  const cut = end - start + 1 > cap;
  if (cut) end = start + cap - 1;
  const length = end - start + 1;
  const partial = asked !== null || cut;
  const headers = {
    'Content-Type': mimeOf(body.extension),
    'Content-Length': String(length),
    'Cache-Control': 'no-store',
    'Accept-Ranges': 'bytes',
    'Content-Disposition': `attachment; filename="${fileName(body.name, body.createdAtMs, body.extension)}"`,
  };
  if (partial) headers['Content-Range'] = `bytes ${start}-${end}/${size}`;
  if (request.method === 'HEAD') return new Response(null, { status: partial ? 206 : 200, headers });

  const { readable, writable } = new FixedLengthStream(length);
  ctx.waitUntil(copy(env, id, parts, start, end + 1, writable));
  return new Response(readable, { status: partial ? 206 : 200, headers });
}

/** Writes the bytes [from, to) of the recording, shelf by shelf, into [writable]. */
async function copy(env, id, parts, from, to, writable) {
  try {
    for (const part of parts) {
      let a = Math.max(from, part.start);
      const b = Math.min(to, part.start + part.bytes);
      if (a >= b) continue;
      const shard = env.SHARD.get(env.SHARD.idFromName(`${id}:${part.idx}`));
      while (a < b) {
        const next = Math.min(b, a + SLICE);
        const res = await shard.fetch(`https://shard/read?from=${a - part.start}&to=${next - part.start}`);
        await res.body.pipeTo(writable, { preventClose: true });
        a = next;
      }
    }
    await writable.close();
  } catch (e) {
    // the phone went away, or the job was deleted while it was being fetched
    await writable.abort(e).catch(() => {});
  }
}
