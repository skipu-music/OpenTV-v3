// The whole server, run locally, recording a pretend channel. (npm test)
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { CODE, joined, origin, segment, sleep, worker } from './helpers.mjs';

let tv;
let s;
before(async () => {
  tv = await origin();
  s = await worker({ SHARD_LIMIT_BYTES: 100_000, DOWNLOAD_CAP_BYTES: 90_000 });
});
after(() => {
  s?.stop();
  tv?.close();
});

async function record(path, extra) {
  const id = await s.create(tv.base + path, extra);
  return s.waitFor(id, s.finished);
}

test('the door: ping is open, everything else needs the code', async () => {
  assert.equal((await fetch(`${s.base}/ping`)).status, 200);
  assert.equal((await fetch(`${s.base}/info`)).status, 401);
  assert.equal((await fetch(`${s.base}/info`, { headers: { Authorization: 'Bearer wrong' } })).status, 401);
  const info = (await s.call('GET', '/info')).json;
  assert.equal(info.version, 1);
  assert.equal(info.maxRunning, 2);
  assert.equal(info.usedBytes, 0);
  assert.equal(info.freeBytes, info.totalBytes);
});

test('bad requests', async () => {
  assert.equal((await s.call('POST', '/jobs', { url: 'file:///etc/passwd' })).status, 400);
  assert.equal((await s.call('POST', '/jobs', { url: `${tv.base}/vod/i.m3u8`, quality: 'HUGE' })).status, 400);
  assert.equal((await s.call('POST', '/jobs', { url: `${tv.base}/vod/i.m3u8`, stopAfterMs: -5 })).status, 400);
  assert.equal((await s.call('PUT', '/jobs', {})).status, 405);
  assert.equal((await s.call('GET', '/jobs/aaaaaaaaaaaaaaaaaaaaaa')).status, 404);
  assert.equal((await s.call('GET', '/nothing')).status, 404);
});

test('records a playlist, over several shelves, and sends back exactly those bytes', async () => {
  const job = await record('/vod/i.m3u8');
  assert.equal(job.state, 'done', JSON.stringify(job));
  assert.equal(job.reason, 'ENDED');
  assert.equal(job.durationMs, 8000);
  assert.equal(job.extension, 'ts');
  const want = joined(0, 8);
  assert.equal(job.bytes, want.length);
  const got = await s.download(job.id);
  assert.ok(got.data.equals(want));
  assert.ok(got.requests > 1, 'the download cap splits it');

  // ranges that cross from one shelf to the next
  for (const [a, b] of [[0, 0], [99_990, 100_010], [150_000, 239_999], [want.length - 5, want.length - 1]]) {
    const r = await s.call('GET', `/jobs/${job.id}/file`, undefined, { Range: `bytes=${a}-${b}` });
    assert.equal(r.status, 206);
    assert.equal(r.headers.get('content-range'), `bytes ${a}-${b}/${want.length}`);
    assert.ok(r.bytes.equals(want.subarray(a, b + 1)), `range ${a}-${b}`);
  }
  assert.equal((await s.call('GET', `/jobs/${job.id}/file`, undefined, { Range: `bytes=${want.length}-` })).status, 416);
  const head = await s.call('HEAD', `/jobs/${job.id}/file`);
  assert.equal(head.status, 206);

  const list = (await s.call('GET', '/jobs')).json.jobs;
  assert.equal(list[0].id, job.id);
  assert.equal(list[0].name, 'Test');
  assert.equal(JSON.stringify(list).includes(tv.base), false, 'the stream address is never sent back');
  assert.equal((await s.call('GET', '/info')).json.usedBytes, want.length);

  assert.equal((await s.call('DELETE', `/jobs/${job.id}`)).status, 204);
  assert.equal((await s.call('GET', `/jobs/${job.id}`)).status, 404);
  assert.equal((await s.call('GET', '/info')).json.usedBytes, 0);
});

test('encrypted pieces are stored decrypted', async () => {
  const job = await record('/enc/i.m3u8');
  assert.equal(job.reason, 'ENDED', JSON.stringify(job));
  assert.ok((await s.download(job.id)).data.equals(joined(5, 5)));
  await s.call('DELETE', `/jobs/${job.id}`);
});

test('byte-range playlists, also when the channel ignores the range', async () => {
  for (const path of ['/range/i.m3u8', '/norange/i.m3u8']) {
    const job = await record(path);
    assert.equal(job.reason, 'ENDED', `${path} ${JSON.stringify(job)}`);
    assert.ok((await s.download(job.id)).data.equals(joined(0, 4, 1880)), path);
    await s.call('DELETE', `/jobs/${job.id}`);
  }
});

test('master playlist: the asked quality', async () => {
  const best = await record('/multi/master.m3u8', { quality: 'BEST' });
  assert.equal(best.bytes, joined(0, 8).length);
  const saver = await record('/multi/master.m3u8', { quality: 'SAVER' });
  assert.equal(saver.bytes, joined(5, 5).length);
  await s.call('DELETE', `/jobs/${best.id}`);
  await s.call('DELETE', `/jobs/${saver.id}`);
});

test('a missing piece is skipped', async () => {
  const job = await record('/holes/i.m3u8');
  assert.equal(job.state, 'done');
  assert.equal(job.durationMs, 5000);
  await s.call('DELETE', `/jobs/${job.id}`);
});

test('streams that cannot be recorded say why', async () => {
  for (const [path, words] of [['/raw.ts', /cannot be recorded on the server/], ['/split/master.m3u8', /sound separately/],
    ['/drm/i.m3u8', /DRM/], ['/gone.m3u8', /HTTP 404/]]) {
    const job = await record(path);
    assert.equal(job.state, 'failed', `${path} ${JSON.stringify(job)}`);
    assert.match(job.detail, words, path);
    await s.call('DELETE', `/jobs/${job.id}`);
  }
});

test('live: at most two at once; stop saves what there is', async () => {
  const one = await s.create(`${tv.base}/live/i.m3u8`);
  const two = await s.create(`${tv.base}/live/i.m3u8`);
  const third = await s.call('POST', '/jobs', { url: `${tv.base}/live/i.m3u8` });
  assert.equal(third.status, 429);
  assert.equal(third.json.error, 'busy');
  const running = await s.waitFor(one, (j) => j.durationMs >= 5000);
  assert.equal(running.state, 'recording');
  assert.ok(running.awayLeftMs > 0);
  // the file can be fetched while it grows
  const early = await s.call('GET', `/jobs/${one}/file`);
  assert.ok(early.bytes.length > 0);

  const stopped = (await s.call('POST', `/jobs/${one}/stop`, { keepMs: null })).json;
  assert.equal(stopped.state, 'done');
  assert.equal(stopped.reason, 'USER');
  const data = (await s.download(one)).data;
  assert.equal(data.length, stopped.bytes);
  assert.ok(data.subarray(0, early.bytes.length).equals(early.bytes), 'what was already sent does not change');
  // consecutive pieces, none missing, none twice
  const first = data.readUInt32BE(1);
  assert.ok(data.equals(joined(first, data.length / segment(0).length)));

  // stop with keepMs cuts the end off
  await s.waitFor(two, (j) => j.durationMs >= 5000);
  const cut = (await s.call('POST', `/jobs/${two}/stop`, { keepMs: 2500 })).json;
  assert.equal(cut.durationMs, 3000);
  assert.equal(cut.bytes, 3 * segment(0).length);
  assert.equal((await s.download(two)).data.length, cut.bytes);
  await s.call('DELETE', `/jobs/${one}`);
  await s.call('DELETE', `/jobs/${two}`);
});

test('deleting a running recording', async () => {
  const id = await s.create(`${tv.base}/live/i.m3u8`);
  await s.waitFor(id, (j) => j.bytes > 0);
  assert.equal((await s.call('DELETE', `/jobs/${id}`)).status, 204);
  await sleep(2500);
  const info = (await s.call('GET', '/info')).json;
  assert.deepEqual([info.jobs, info.running, info.usedBytes], [0, 0, 0]);
});

test('stop time and a break', async () => {
  const id = await s.create(`${tv.base}/live/i.m3u8`, { stopAfterMs: 8000, breaks: [{ startMs: 2000, lengthMs: 2000 }] });
  const planned = await s.waitFor(id, (j) => j.durationMs >= 1000);
  assert.equal(planned.stopAfterMs, 8000);
  assert.equal(planned.awayLeftMs, null);
  const job = await s.waitFor(id, s.finished);
  assert.equal(job.reason, 'TIMER', JSON.stringify(job));
  assert.equal(job.durationMs, 6000);
  assert.equal(job.bytes, 6 * segment(0).length);
  await s.call('DELETE', `/jobs/${id}`);
});

test('pause leaves that part out', async () => {
  const id = await s.create(`${tv.base}/live/i.m3u8`);
  await s.waitFor(id, (j) => j.durationMs >= 3000);
  const paused = (await s.call('POST', `/jobs/${id}/pause`)).json;
  assert.equal(paused.paused, true);
  const frozen = paused.durationMs;
  await sleep(4000);
  const still = (await s.call('GET', `/jobs/${id}`)).json;
  assert.ok(still.durationMs <= frozen + 1000);
  assert.ok(still.elapsedMs >= frozen + 2000);
  assert.equal((await s.call('POST', `/jobs/${id}/resume`)).json.paused, false);
  await s.waitFor(id, (j) => j.durationMs >= still.durationMs + 2000);
  await s.call('DELETE', `/jobs/${id}`);
});

test('wrong codes are slowed down', async () => {
  let last;
  for (let i = 0; i < 12; i++) last = await fetch(`${s.base}/info`, { headers: { Authorization: `Bearer no${i}` } });
  assert.equal(last.status, 429);
  assert.equal((await s.call('GET', '/info', undefined, { Authorization: `Bearer ${CODE}` })).status, 429);
});
