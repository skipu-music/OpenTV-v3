// Daily schedules: the server starts and ends recordings by itself. (npm test)
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { nextWindow, parseSchedule } from '../src/rules.js';
import { origin, sleep, worker } from './helpers.mjs';

const utc = (text) => Date.parse(`${text}Z`);

test('the window of a schedule, in the time of the phone', () => {
  const s = { tz: 'Asia/Dhaka', startMinute: 20 * 60, endMinute: 21 * 60, doneStartMs: 0 };
  const today = { startMs: utc('2026-12-27T14:00:00'), endMs: utc('2026-12-27T15:00:00') };
  assert.deepEqual(nextWindow(s, utc('2026-12-27T13:00:00')), today);
  assert.deepEqual(nextWindow(s, utc('2026-12-27T14:30:00')), today, 'in the middle of it');
  const tomorrow = { startMs: utc('2026-12-28T14:00:00'), endMs: utc('2026-12-28T15:00:00') };
  assert.deepEqual(nextWindow(s, utc('2026-12-27T15:00:00')), tomorrow, 'it is over');
  assert.deepEqual(nextWindow({ ...s, doneStartMs: today.startMs }, utc('2026-12-27T14:30:00')), tomorrow, 'stopped by the viewer: not again today');
});

test('a window over midnight, and clocks that change', () => {
  const night = { tz: 'Asia/Dhaka', startMinute: 23 * 60, endMinute: 60, doneStartMs: 0 };
  assert.deepEqual(nextWindow(night, utc('2026-12-27T18:30:00')), { startMs: utc('2026-12-27T17:00:00'), endMs: utc('2026-12-27T19:00:00') });
  const york = { tz: 'America/New_York', startMinute: 9 * 60, endMinute: 10 * 60, doneStartMs: 0 };
  assert.equal(nextWindow(york, utc('2027-03-12T00:00:00')).startMs, utc('2027-03-12T14:00:00'));
  assert.equal(nextWindow(york, utc('2027-03-15T00:00:00')).startMs, utc('2027-03-15T13:00:00'));
});

test('what a schedule needs', () => {
  const good = { owner: 'phone-0001', startMinute: 1200, endMinute: 1260, tz: 'Asia/Dhaka' };
  assert.equal(parseSchedule(good).days, 0);
  for (const wrong of [
    { owner: '' }, { startMinute: 1440 }, { endMinute: 1200 }, { endMinute: 1199 }, { startMinute: 0, endMinute: 361 },
    { days: -1 }, { days: 400 }, { tz: 'Mars/Base' },
  ]) {
    assert.throws(() => parseSchedule({ ...good, ...wrong }), JSON.stringify(wrong));
  }
  assert.ok(parseSchedule({ ...good, startMinute: 1380, endMinute: 60 }), 'over midnight');
});

let tv;
let s;
before(async () => {
  tv = await origin();
  s = await worker({ SCHEDULE_RETRY_SECONDS: 1, SCHEDULE_TRIES: 2, SCHEDULE_END_PAD_SECONDS: 5 });
});
after(() => {
  s?.stop();
  tv?.close();
});

/** A window (in UTC) that began this minute and ends [minutes] after that. */
async function now(minutes) {
  while (new Date().getUTCSeconds() > 20) await sleep(1000);
  const d = new Date();
  const startMinute = d.getUTCHours() * 60 + d.getUTCMinutes();
  return { startMinute, endMinute: (startMinute + minutes) % 1440, tz: 'UTC' };
}
const later = () => {
  const d = new Date(Date.now() + 3 * 3600_000);
  const startMinute = d.getUTCHours() * 60 + d.getUTCMinutes();
  return { startMinute, endMinute: (startMinute + 30) % 1440, tz: 'UTC' };
};
const make = (path, when, extra = {}) => s.call('POST', '/schedules', {
  owner: 'phone-0001', name: 'News', channelId: 'n', url: tv.base + path, ...when, ...extra,
});
const schedule = async (id) => (await s.call('GET', '/schedules')).json.schedules.find((x) => x.id === id);
const jobsOf = async (id) => (await s.call('GET', '/jobs')).json.jobs.filter((j) => j.scheduleId === id);
async function until(get, ok, ms = 30_000) {
  const end = Date.now() + ms;
  let last;
  while (Date.now() < end) {
    last = await get();
    if (ok(last)) return last;
    await sleep(300);
  }
  throw new Error(`timed out: ${JSON.stringify(last)}\n${s.log().slice(-2000)}`);
}

test('bad requests, and the door', async () => {
  assert.equal((await fetch(`${s.base}/schedules`)).status, 401);
  assert.equal((await make('/live/i.m3u8', later(), { owner: 'x' })).status, 400);
  assert.equal((await s.call('POST', '/schedules', { ...later(), owner: 'phone-0001', url: 'file:///x' })).status, 400);
  assert.equal((await s.call('DELETE', '/schedules/aaaaaaaaaaaaaaaaaaaaaa')).status, 404);
  assert.equal((await s.call('PUT', '/schedules', {})).status, 405);
});

test('waits for its time; can be turned off, handed to another phone and deleted', async () => {
  const made = await make('/live/i.m3u8', later());
  assert.equal(made.status, 201, made.bytes.toString());
  const x = made.json;
  assert.ok(x.enabled && !x.recording && x.nextStartMs > Date.now() + 3600_000);
  assert.equal(x.url, undefined, 'the address is never sent back');
  await sleep(1500);
  assert.equal((await jobsOf(x.id)).length, 0);
  const off = (await s.call('POST', `/schedules/${x.id}/off`, {})).json;
  assert.equal(off.enabled, false);
  assert.equal(off.nextStartMs, null);
  assert.equal((await s.call('POST', `/schedules/${x.id}/on`, {})).json.enabled, true);
  assert.equal((await s.call('POST', `/schedules/${x.id}/take`, { owner: 'phone-0002' })).json.owner, 'phone-0002');
  assert.equal((await s.call('DELETE', `/schedules/${x.id}`)).status, 204);
  assert.equal(await schedule(x.id), undefined);
});

test('starts by itself, ends at its time, and a one-day schedule is then over', { timeout: 200_000 }, async () => {
  const when = await now(1 + 1);
  const x = (await make('/live/i.m3u8', when, { days: 1 })).json;
  const [job] = await until(() => jobsOf(x.id), (l) => l.length === 1 && l[0].state === 'recording');
  assert.equal(job.owner, 'phone-0001');
  assert.equal(job.name, 'News');
  assert.equal(job.awayLimitMs, 0, 'the phone being away does not stop it');
  assert.ok(job.stopAfterMs > 30_000 && job.stopAfterMs <= 125_000);
  const endMs = Math.floor(job.createdAtMs / 60_000) * 60_000 + 120_000;
  assert.ok(job.createdAtMs + job.stopAfterMs >= endMs + 4_000, 'goes on a little after the end time');
  assert.equal((await schedule(x.id)).recording, true);
  const done = await until(() => jobsOf(x.id), (l) => l[0]?.state === 'done', 150_000);
  assert.equal(done[0].reason, 'TIMER');
  const end = Date.now();
  assert.ok(new Date(end).getUTCSeconds() < 30, `ended on the minute, not at second ${new Date(end).getUTCSeconds()}`);
  const over = await until(() => schedule(x.id), (v) => !v.enabled);
  assert.equal(over.runsLeft, 0);
  assert.equal(over.nextStartMs, null);
  assert.equal((await jobsOf(x.id)).length, 1);
  await s.call('DELETE', `/schedules/${x.id}`);
  await s.call('DELETE', `/jobs/${done[0].id}`);
});

test('stopped by the viewer: not started again that day', async () => {
  const x = (await make('/live/i.m3u8', await now(10))).json;
  const [job] = await until(() => jobsOf(x.id), (l) => l[0]?.state === 'recording');
  assert.equal((await s.call('POST', `/jobs/${job.id}/stop`, {})).json.state, 'done');
  const after = await until(() => schedule(x.id), (v) => !v.recording && v.nextStartMs > Date.now() + 3600_000);
  assert.equal(after.enabled, true);
  await sleep(2500);
  assert.equal((await jobsOf(x.id)).length, 1);
  await s.call('DELETE', `/schedules/${x.id}`);
  await s.call('DELETE', `/jobs/${job.id}`);
});

test('a channel that gives nothing is tried again, then left with the reason', async () => {
  const x = (await make('/drm/i.m3u8', await now(10))).json;
  const after = await until(() => schedule(x.id), (v) => !v.recording && v.nextStartMs > Date.now() + 3600_000, 40_000);
  assert.match(after.lastNote, /protected/);
  assert.equal((await jobsOf(x.id)).length, 1, 'only the last try is kept');
  await s.call('DELETE', `/schedules/${x.id}`);
});

test("the channel's next address is tried when the first gives nothing", async () => {
  const x = (await make('/drm/i.m3u8', await now(10), { altUrls: [`${tv.base}/live/i.m3u8`] })).json;
  const [job] = await until(() => jobsOf(x.id), (l) => l.some((j) => j.state === 'recording' && j.bytes > 0), 40_000);
  await s.call('POST', `/jobs/${job.id}/stop`, {});
  await s.call('DELETE', `/schedules/${x.id}`);
  await s.call('DELETE', `/jobs/${job.id}`);
});
