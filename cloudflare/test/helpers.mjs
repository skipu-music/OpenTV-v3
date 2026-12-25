// A pretend TV channel (a small HLS server) and a local copy of the Worker ("wrangler dev"). Nothing leaves this computer.
import { spawn } from 'node:child_process';
import { createCipheriv } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const CODE = 'test-only-access-code-000000';
export const KEY = Buffer.from('0123456789abcdef');
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** Segment number [n]: transport-stream-like packets (0x47 first) that say which segment they belong to. */
export function segment(n, size = 188 * 200) {
  const b = Buffer.alloc(size, n % 251);
  for (let i = 0; i < size; i += 188) {
    b[i] = 0x47;
    b.writeUInt32BE(n, i + 1);
    b.writeUInt32BE(i, i + 5);
  }
  return b;
}
export const joined = (from, count, size) => Buffer.concat(Array.from({ length: count }, (_, i) => segment(from + i, size)));

function encrypt(data, iv) {
  const c = createCipheriv('aes-128-cbc', KEY, iv);
  return Buffer.concat([c.update(data), c.final()]);
}
const seqIv = (n) => {
  const iv = Buffer.alloc(16);
  iv.writeUInt32BE(n, 12);
  return iv;
};

export async function origin() {
  const state = { start: Date.now(), frozenAt: null };
  const server = createServer((req, res) => {
    const url = new URL(req.url, 'http://x');
    const send = (body, type = 'application/vnd.apple.mpegurl', status = 200) => {
      res.writeHead(status, { 'Content-Type': type, 'Content-Length': Buffer.byteLength(body) });
      res.end(body);
    };
    const list = (lines) => send(['#EXTM3U', '#EXT-X-TARGETDURATION:1', ...lines, ''].join('\n'));
    const vod = (count, extra = () => [], first = 0) => list([`#EXT-X-MEDIA-SEQUENCE:${first}`,
      ...Array.from({ length: count }, (_, i) => [...extra(first + i), '#EXTINF:1.0,', `s${first + i}.ts`]).flat(), '#EXT-X-ENDLIST']);
    const p = url.pathname;
    let m;
    if (p === '/vod/i.m3u8') return vod(8);
    if (p === '/enc/i.m3u8') return list(['#EXT-X-MEDIA-SEQUENCE:5', '#EXT-X-KEY:METHOD=AES-128,URI="key.bin"',
      ...[5, 6, 7].flatMap((n) => ['#EXTINF:1.0,', `s${n}.ts`]),
      '#EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x000102030405060708090a0b0c0d0e0f',
      ...[8, 9].flatMap((n) => ['#EXTINF:1.0,', `x${n}.ts`]), '#EXT-X-ENDLIST']);
    if (p === '/enc/key.bin') return send(KEY, 'application/octet-stream');
    if ((m = /^\/enc\/s(\d+)\.ts$/.exec(p))) return send(encrypt(segment(+m[1]), seqIv(+m[1])), 'video/mp2t');
    if ((m = /^\/enc\/x(\d+)\.ts$/.exec(p))) return send(encrypt(segment(+m[1]), Buffer.from([...Array(16).keys()])), 'video/mp2t');
    if (p === '/range/i.m3u8' || p === '/norange/i.m3u8') return list(['#EXT-X-MEDIA-SEQUENCE:0',
      ...[0, 1, 2, 3].flatMap((i) => ['#EXTINF:1.0,', `#EXT-X-BYTERANGE:1880${i ? '' : '@0'}`, 'all.ts']), '#EXT-X-ENDLIST']);
    if (p === '/range/all.ts' || p === '/norange/all.ts') {
      const all = joined(0, 4, 1880);
      const r = /bytes=(\d+)-(\d+)/.exec(req.headers.range || '');
      if (r && p.startsWith('/range/')) return send(all.subarray(+r[1], +r[2] + 1), 'video/mp2t', 206);
      return send(all, 'video/mp2t');
    }
    if (p === '/multi/master.m3u8') return send(['#EXTM3U', '#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1280x720',
      '/vod/i.m3u8', '#EXT-X-STREAM-INF:BANDWIDTH=200000,RESOLUTION=640x360', '/enc/i.m3u8', ''].join('\n'));
    if (p === '/split/master.m3u8') return send(['#EXTM3U', '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",URI="a.m3u8"',
      '#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1280x720,AUDIO="a"', '/vod/i.m3u8', ''].join('\n'));
    if (p === '/drm/i.m3u8') return list(['#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://k"', '#EXTINF:1.0,', 's0.ts']);
    if (p === '/holes/i.m3u8') return vod(6);
    if (p === '/holes/s2.ts') return send('no', 'text/plain', 404);
    if (p === '/live/i.m3u8' || p === '/quiet/i.m3u8') {
      // A new one-second piece every second; "/quiet" stops producing after four seconds.
      let now = Math.floor((Date.now() - state.start) / 1000) + 10;
      if (p === '/quiet/i.m3u8') now = (state.quiet ??= now);
      return list([`#EXT-X-MEDIA-SEQUENCE:${now - 5}`, ...[...Array(6).keys()].flatMap((i) => ['#EXTINF:1.0,', `s${now - 5 + i}.ts`])]);
    }
    if ((m = /\/s(\d+)\.ts$/.exec(p))) return send(segment(+m[1]), 'video/mp2t');
    if (p === '/raw.ts') {
      res.writeHead(200, { 'Content-Type': 'video/mp2t' });
      res.write(segment(1));
      const timer = setInterval(() => res.write(segment(2)), 200);
      res.on('close', () => clearInterval(timer));
      return;
    }
    send('not here', 'text/plain', 404);
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const base = `http://127.0.0.1:${server.address().port}`;
  return { base, close: () => { server.closeAllConnections(); server.close(); } };
}

let nextPort = 8900 + Math.floor(Math.random() * 500);

export async function worker(vars = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'opentv-worker-'));
  const port = nextPort++;
  const root = fileURLToPath(new URL('..', import.meta.url));
  const args = [join(root, 'node_modules/wrangler/bin/wrangler.js'), 'dev', '--ip', '127.0.0.1', '--port', String(port),
    '--inspector-port', String(port + 1000), '--persist-to', dir,
    ...Object.entries({ ACCESS_CODE: CODE, ...vars }).flatMap(([k, v]) => ['--var', `${k}:${v}`])];
  const child = spawn(process.execPath, args, {
    cwd: root,
    detached: true,
    env: { ...process.env, CI: 'true', WRANGLER_SEND_METRICS: 'false', WRANGLER_HIDE_BANNER: 'true', NO_PROXY: '127.0.0.1,localhost' },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let log = '';
  child.stdout.on('data', (d) => { log += d; });
  child.stderr.on('data', (d) => { log += d; });
  const base = `http://127.0.0.1:${port}`;
  const stop = () => {
    try { process.kill(-child.pid, 'SIGKILL'); } catch { /* already gone */ }
    rmSync(dir, { recursive: true, force: true });
  };
  for (let i = 0; ; i++) {
    try {
      if ((await fetch(`${base}/ping`)).ok) break;
    } catch { /* not up yet */ }
    if (i > 200 || child.exitCode !== null) {
      stop();
      throw new Error(`wrangler dev did not start:\n${log}`);
    }
    await sleep(200);
  }

  const call = async (method, path, body, headers = {}) => {
    const res = await fetch(base + path, {
      method,
      headers: { Authorization: `Bearer ${CODE}`, ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const bytes = Buffer.from(await res.arrayBuffer());
    let json = null;
    if ((res.headers.get('content-type') || '').startsWith('application/json')) json = JSON.parse(bytes.toString());
    return { status: res.status, headers: res.headers, bytes, json };
  };
  const waitFor = async (id, ok, ms = 30_000) => {
    const end = Date.now() + ms;
    let job;
    while (Date.now() < end) {
      job = (await call('GET', `/jobs/${id}`)).json;
      if (ok(job)) return job;
      await sleep(250);
    }
    throw new Error(`timed out; last answer: ${JSON.stringify(job)}\n${log.slice(-2000)}`);
  };
  const create = async (url, extra = {}) => {
    const r = await call('POST', '/jobs', { url, name: 'Test', channelId: 't', ...extra });
    if (r.status !== 201) throw new Error(`create failed ${r.status} ${r.bytes}`);
    return r.json.id;
  };
  const finished = (j) => j.state === 'done' || j.state === 'failed';
  /** Downloads the way the app does: ask again from where the last answer ended. */
  const download = async (id) => {
    const parts = [];
    let from = 0;
    let requests = 0;
    for (;;) {
      const r = await call('GET', `/jobs/${id}/file`, undefined, from ? { Range: `bytes=${from}-` } : {});
      if (r.status === 416) break;
      if (r.status !== 200 && r.status !== 206) throw new Error(`download ${r.status} ${r.bytes}`);
      requests++;
      parts.push(r.bytes);
      from += r.bytes.length;
      const total = /\/(\d+)$/.exec(r.headers.get('content-range') || '');
      if (!total || from >= Number(total[1])) break;
    }
    return { data: Buffer.concat(parts), requests };
  };
  return { base, call, create, waitFor, finished, download, stop, log: () => log };
}
