// Run with: node --test scripts/test
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { formatStatus, loadOffered, probeAll, probeChannel, probeStream } from '../stream-probe.mjs';

let server, base, flakyHits = 0;
test.before(async () => {
  server = http.createServer((req, res) => {
    const p = req.url.split('?')[0];
    const send = (code, type, body) => { res.writeHead(code, { 'content-type': type }); res.end(body); };
    switch (p) {
      case '/master.m3u8': return send(200, 'application/vnd.apple.mpegurl', '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nv1/media.m3u8\n');
      case '/v1/media.m3u8': return send(200, 'application/vnd.apple.mpegurl', '#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg1.ts\n#EXTINF:6,\nseg2.ts\n');
      case '/v1/seg1.ts': case '/v1/seg2.ts': return send(200, 'video/mp2t', Buffer.alloc(4096, 1));
      case '/bom.m3u8': return send(200, 'text/plain', '\uFEFF#EXTM3U\n#EXTINF:6,\n/v1/seg1.ts\n');
      case '/seg404.m3u8': return send(200, 'application/x-mpegURL', '#EXTM3U\n#EXTINF:6,\nmissing.ts\n');
      case '/empty.m3u8': return send(200, 'application/x-mpegURL', '#EXTM3U\n#EXT-X-TARGETDURATION:6\n');
      case '/html': return send(200, 'text/html', '<!doctype html><html>Not here</html>');
      case '/gone': return send(404, 'text/plain', 'no');
      case '/err500': return send(500, 'text/plain', 'boom');
      case '/forbidden': return send(403, 'text/plain', 'geo');
      case '/direct.ts': return send(200, 'video/mp2t', Buffer.alloc(8192, 2));
      case '/zero': return send(200, 'video/mp2t', '');
      case '/slow': return; // never answers
      case '/flaky.m3u8':
        flakyHits++;
        if (flakyHits === 1) return send(500, 'text/plain', 'try again');
        return send(200, 'application/x-mpegURL', '#EXTM3U\n#EXTINF:6,\n/v1/seg1.ts\n');
      case '/loop.m3u8': return send(200, 'application/x-mpegURL', '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nloop.m3u8\n');
      default: return send(404, 'text/plain', 'nope');
    }
  });
  await new Promise(r => server.listen(0, '127.0.0.1', r));
  base = `http://127.0.0.1:${server.address().port}`;
});
test.after(() => { server.closeAllConnections?.(); server.close(); });

const quick = { timeoutMs: 600, retries: 0 };
const status = async (path, opts = quick) => (await probeStream(base + path, opts)).status;

test('a master playlist whose variant and segments answer is alive', async () => {
  assert.equal(await status('/master.m3u8'), 'alive');
});
test('a playlist with a byte-order mark and an absolute segment path is alive', async () => {
  assert.equal(await status('/bom.m3u8'), 'alive');
});
test('a playlist whose segment is missing is dead', async () => {
  const v = await probeStream(base + '/seg404.m3u8', quick);
  assert.equal(v.status, 'dead'); assert.match(v.reason, /404/);
});
test('a playlist without segments is dead', async () => assert.equal(await status('/empty.m3u8'), 'dead'));
test('a web page instead of a stream is dead', async () => assert.equal(await status('/html'), 'dead'));
test('404 and 500 are dead', async () => {
  assert.equal(await status('/gone'), 'dead');
  assert.equal(await status('/err500'), 'dead');
});
test('403 is "restricted": it may only be blocked for the checker, so the channel is kept', async () => {
  assert.equal(await status('/forbidden'), 'restricted');
});
test('a plain stream that sends data is alive; one that sends nothing is dead', async () => {
  assert.equal(await status('/direct.ts'), 'alive');
  assert.equal(await status('/zero'), 'dead');
});
test('a server that never answers is dead after the time-out', async () => {
  const t = Date.now();
  const v = await probeStream(base + '/slow', { timeoutMs: 300, retries: 0 });
  assert.equal(v.status, 'dead'); assert.equal(v.reason, 'timeout');
  assert.ok(Date.now() - t < 3000);
});
test('a closed port is dead', async () => {
  assert.equal((await probeStream('http://127.0.0.1:1/x.m3u8', quick)).status, 'dead');
});
test('a playlist that points to itself does not loop for ever', async () => {
  assert.equal(await status('/loop.m3u8'), 'dead');
});
test('one 500 is retried and the second answer counts', async () => {
  flakyHits = 0;
  assert.equal((await probeStream(base + '/flaky.m3u8', { timeoutMs: 600, retries: 1, retryDelayMs: 10 })).status, 'alive');
});

test('a channel works if any stream works', async () => {
  const v = await probeChannel({ id: 'A', streams: [{ u: base + '/gone' }, { u: base + '/master.m3u8' }] }, quick);
  assert.equal(v.status, 'alive');
});
test('a channel whose streams are all dead is dead, unless one only answered "restricted"', async () => {
  assert.equal((await probeChannel({ id: 'B', streams: [{ u: base + '/gone' }, { u: base + '/html' }] }, quick)).status, 'dead');
  assert.equal((await probeChannel({ id: 'C', streams: [{ u: base + '/gone' }, { u: base + '/forbidden' }] }, quick)).status, 'restricted');
  assert.equal((await probeChannel({ id: 'D', streams: [] }, quick)).status, 'dead');
});

test('probeAll tests everything, and stops starting new tests after the deadline', async () => {
  const chans = Array.from({ length: 30 }, (_, i) => ({ id: 'c' + i, streams: [{ u: base + (i % 2 ? '/gone' : '/master.m3u8') }] }));
  const all = await probeAll(chans, { concurrency: 5, ...quick });
  assert.equal([...all.values()].filter(v => v.status === 'alive').length, 15);
  assert.equal([...all.values()].filter(v => v.status === 'dead').length, 15);
  const late = await probeAll(chans, { concurrency: 5, deadlineMs: Date.now() - 1, ...quick });
  assert.ok([...late.values()].every(v => v.status === 'unchecked'));
});

test('loadOffered: the four countries in full, other countries only with their sports channels', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'opentv-data-'));
  try {
    await mkdir(join(dir, 'g'));
    const ch = (id, n, ...urls) => ({ id, n, l: '', c: [], s: urls.map(u => ({ u })) });
    await writeFile(join(dir, 'BD.json'), JSON.stringify([ch('Somoy.bd', 'Somoy', 'https://a/1.m3u8')]));
    await writeFile(join(dir, 'IN.json'), JSON.stringify([ch('Star.in', 'Star', 'https://a/2.m3u8')]));
    await writeFile(join(dir, 'GB.json'), JSON.stringify([ch('Sky.uk', 'Sky Sports', 'https://a/3.m3u8'), ch('BBC.uk', 'BBC One', 'https://a/4.m3u8')]));
    await writeFile(join(dir, 'FR.json'), JSON.stringify([ch('TF1.fr', 'TF1', 'https://a/5.m3u8')]));
    await writeFile(join(dir, 'g', 'sports.json'), JSON.stringify([
      { cc: 'IN', id: 'Star.in', n: 'Star', l: '' }, { cc: 'GB', id: 'Sky.uk', n: 'Sky Sports', l: '' },
    ]));
    const got = (await loadOffered(dir)).map(c => c.id).sort();
    assert.deepEqual(got, ['Sky.uk', 'Somoy.bd', 'Star.in']); // no BBC, no TF1, no duplicates
  } finally { await rm(dir, { recursive: true, force: true }); }
});

test('formatStatus writes the exact text the app reads', () => {
  const text = formatStatus({ generated: '2026-12-19T03:00:00Z', checked: 2500, deadIds: ['Fox.au', 'CNN.us', 'CNN.us'] });
  assert.equal(text, 'OPENTV-STREAM-STATUS 1\ngenerated=2026-12-19T03:00:00Z\nchecked=2500\ndead=2\n---\nCNN.us\nFox.au\n');
});
