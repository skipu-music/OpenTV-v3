// The server's own limits, with very small values so that they are reached in seconds.
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { origin, segment, sleep, worker } from './helpers.mjs';

let tv;
before(async () => { tv = await origin(); });
after(() => tv?.close());

test('the phone goes away; a late stop cuts the file back', async () => {
  const s = await worker({ AWAY_LIMIT_SECONDS: 6 });
  try {
    const id = await s.create(`${tv.base}/live/i.m3u8`);
    await sleep(11_000); // not a word from the phone
    const job = (await s.call('GET', `/jobs/${id}`)).json;
    assert.equal(job.state, 'done', JSON.stringify(job));
    assert.equal(job.reason, 'PHONE_AWAY');
    assert.ok(job.durationMs >= 6000);
    const cut = (await s.call('POST', `/jobs/${id}/stop`, { keepMs: 4000 })).json;
    assert.equal(cut.reason, 'USER');
    assert.equal(cut.durationMs, 4000);
    assert.equal(cut.bytes, 4 * segment(0).length);
    assert.equal((await s.download(id)).data.length, cut.bytes);
    const again = (await s.call('POST', `/jobs/${id}/stop`, { keepMs: 1000 })).json;
    assert.equal(again.bytes, cut.bytes, 'only once');
  } finally {
    s.stop();
  }
});

test('a quiet channel, the length limit, and old recordings making room', async () => {
  const s = await worker({ NO_DATA_SECONDS: 4, MAX_JOB_SECONDS: 5, MAX_JOBS: 2 });
  try {
    const quiet = await s.create(`${tv.base}/quiet/i.m3u8`);
    const long = await s.create(`${tv.base}/live/i.m3u8`);
    const q = await s.waitFor(quiet, s.finished);
    assert.equal(q.reason, 'NO_DATA', JSON.stringify(q));
    const l = await s.waitFor(long, s.finished);
    assert.equal(l.reason, 'TIME_LIMIT', JSON.stringify(l));
    const third = await s.create(`${tv.base}/vod/i.m3u8`);
    const ids = (await s.call('GET', '/jobs')).json.jobs.map((j) => j.id);
    assert.equal(ids.length, 2);
    // the one that ended first had to make room
    const [older, newer] = [q, l].sort((x, y) => x.endedAtMs - y.endedAtMs).map((j) => j.id);
    assert.ok(ids.includes(third) && ids.includes(newer) && !ids.includes(older));
  } finally {
    s.stop();
  }
});

test('the storage limit', async () => {
  const s = await worker({ QUOTA_BYTES: 120_000, MIN_FREE_BYTES: 10_000 });
  try {
    const id = await s.create(`${tv.base}/vod/i.m3u8`);
    const job = await s.waitFor(id, s.finished);
    assert.equal(job.state, 'done');
    assert.equal(job.reason, 'DISK_FULL', JSON.stringify(job));
    const info = (await s.call('GET', '/info')).json;
    assert.equal(info.freeBytes, 0);
    const refused = await s.call('POST', '/jobs', { url: `${tv.base}/vod/i.m3u8` });
    assert.equal(refused.status, 507);
    assert.equal(refused.json.error, 'disk_full');
  } finally {
    s.stop();
  }
});

test('a server without a code refuses everyone', async () => {
  const s = await worker({ ACCESS_CODE: 'short' });
  try {
    assert.equal((await s.call('GET', '/info')).status, 500);
  } finally {
    s.stop();
  }
});
