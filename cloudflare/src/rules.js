// Pure rules, no network and no storage: the viewer's timer, byte ranges and file names.
// They answer the same way as server/server.py, so the app cannot tell the two servers apart.

export const MAX_PLAN_MS = 24 * 3600 * 1000;
export const MAX_BREAKS = 40;

export class ApiError extends Error {
  constructor(status, code, detail) {
    super(code);
    this.status = status;
    this.code = code;
    this.detail = detail;
  }
}

const bad = (detail) => new ApiError(400, 'bad_request', detail);
const isInt = (v) => typeof v === 'number' && Number.isSafeInteger(v);

/** Drops empty breaks, orders them, joins those that touch or overlap, and cuts them to the stop time. */
export function normaliseBreaks(raw, stopAfterMs) {
  const cleaned = raw
    .filter(([, len]) => len > 0)
    .map(([start, len]) => [Math.max(0, start), start + len])
    .filter(([a, b]) => b > a)
    .sort((x, y) => x[0] - y[0] || x[1] - y[1]);
  let joined = [];
  for (const [a, b] of cleaned) {
    const last = joined[joined.length - 1];
    if (last && a <= last[1]) last[1] = Math.max(last[1], b);
    else joined.push([a, b]);
  }
  if (stopAfterMs > 0) joined = joined.filter(([a]) => a < stopAfterMs).map(([a, b]) => [a, Math.min(b, stopAfterMs)]);
  return joined.slice(0, MAX_BREAKS);
}

/** The optional "stopAfterMs" and "breaks" of POST /jobs. */
export function parsePlan(body) {
  const stop = body.stopAfterMs ?? 0;
  if (!isInt(stop) || stop < 0 || stop > MAX_PLAN_MS) throw bad('stopAfterMs must be an integer from 0 to 86400000');
  const raw = body.breaks ?? [];
  if (!Array.isArray(raw) || raw.length > MAX_BREAKS) throw bad(`breaks must be a list of at most ${MAX_BREAKS} items`);
  const windows = raw.map((item) => {
    if (!item || typeof item !== 'object') throw bad('each break must be an object with startMs and lengthMs');
    const { startMs, lengthMs } = item;
    if (!isInt(startMs) || !isInt(lengthMs) || startMs < 0 || lengthMs < 0 || startMs > MAX_PLAN_MS || lengthMs > MAX_PLAN_MS) {
      throw bad('startMs and lengthMs must be integers from 0 to 86400000');
    }
    return [startMs, lengthMs];
  });
  return { stopAfterMs: stop, breaks: normaliseBreaks(windows, stop) };
}

export const inBreak = (breaks, t) => breaks.some(([a, b]) => t >= a && t < b);
export const stopDue = (stopAfterMs, t) => stopAfterMs > 0 && t >= stopAfterMs;

/** 'keep', 'skip' or 'stop' for the piece that starts at [startMs]: decided by its middle. */
export function decide(plan, startMs, durationMs) {
  const middle = startMs + Math.floor(Math.max(0, durationMs) / 2);
  if (stopDue(plan.stopAfterMs, middle)) return 'stop';
  return inBreak(plan.breaks, middle) ? 'skip' : 'keep';
}

/** A single byte range -> [start, end] inclusive, 'unsatisfiable', or null (serve everything). */
export function parseRange(header, size) {
  if (!header) return null;
  const m = /^\s*bytes\s*=\s*(\d*)\s*-\s*(\d*)\s*$/i.exec(header);
  if (!m || (m[1] === '' && m[2] === '')) return null;
  const first = m[1] === '' ? null : Number(m[1]);
  const last = m[2] === '' ? null : Number(m[2]);
  if (first === null) {
    if (last === 0 || size <= 0) return 'unsatisfiable';
    return [Math.max(0, size - last), size - 1];
  }
  if (last !== null && last < first) return null;
  if (first >= size) return 'unsatisfiable';
  return [first, Math.min(last ?? size - 1, size - 1)];
}

export function fileName(name, createdMs, extension) {
  const base = String(name || '').replace(/[^\x20-\x7e]/g, '').replace(/[^A-Za-z0-9._-]+/g, '_')
    .replace(/^[._-]+|[._-]+$/g, '').slice(0, 50);
  const d = new Date(createdMs);
  const two = (n) => String(n).padStart(2, '0');
  const stamp = `${d.getUTCFullYear()}${two(d.getUTCMonth() + 1)}${two(d.getUTCDate())}-${two(d.getUTCHours())}${two(d.getUTCMinutes())}`;
  return `${base || 'recording'}-${stamp}.${extension || 'ts'}`;
}

const MIME = { ts: 'video/mp2t', mp4: 'video/mp4', aac: 'audio/aac', mp3: 'audio/mpeg' };
export const mimeOf = (extension) => MIME[extension] || 'application/octet-stream';

/** A whole-number setting from the environment. */
export function setting(env, name, fallback, min = 0) {
  const v = Number(env[name]);
  return env[name] !== undefined && env[name] !== '' && Number.isFinite(v) && v >= min ? v : fallback;
}

// ---- daily schedules ---------------------------------------------------------------------------------------
export const MAX_SCHEDULES = 10;
export const MAX_SCHEDULE_MINUTES = 6 * 60; // the longest one recording may be
const MIN_LEFT_MS = 30_000; // a window with less than this left is not worth starting

/** The calendar fields of [t] as clocks in [timeZone] show them. Throws for a time zone that does not exist. */
function wallClock(timeZone, t) {
  const format = new Intl.DateTimeFormat('en-US', {
    timeZone, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit',
  });
  return Object.fromEntries(format.formatToParts(new Date(t)).map((p) => [p.type, Number(p.value)]));
}

function offsetAt(timeZone, t) {
  const c = wallClock(timeZone, t);
  return Date.UTC(c.year, c.month - 1, c.day, c.hour % 24, c.minute, c.second) - Math.floor(t / 1000) * 1000;
}

/** The moment when clocks in [timeZone] show minute [minutes] of the day (year, month 0-11, day). */
function momentOf(timeZone, year, month, day, minutes) {
  const wall = Date.UTC(year, month, day, 0, minutes);
  return wall - offsetAt(timeZone, wall - offsetAt(timeZone, wall));
}

/** The window of [s] that is running now, or else the next one; windows up to [s.doneStartMs] are over with. */
export function nextWindow(s, now) {
  const today = wallClock(s.tz, now);
  const length = s.endMinute > s.startMinute ? 0 : 24 * 60; // it ends the next day
  for (let ahead = -1; ahead <= 2; ahead++) {
    const d = new Date(Date.UTC(today.year, today.month - 1, today.day + ahead));
    const [year, month, day] = [d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()];
    const startMs = momentOf(s.tz, year, month, day, s.startMinute);
    const endMs = momentOf(s.tz, year, month, day, s.endMinute + length);
    if (endMs - now < MIN_LEFT_MS) continue;
    if (s.doneStartMs && startMs <= s.doneStartMs) continue;
    return { startMs, endMs };
  }
  return null;
}

export function isOwner(v) {
  return typeof v === 'string' && /^[A-Za-z0-9_-]{8,64}$/.test(v);
}

/** The fields of POST /schedules that a single recording does not have. */
export function parseSchedule(body) {
  const { owner, startMinute, endMinute, tz } = body;
  const days = body.days ?? 0;
  const minute = (v) => isInt(v) && v >= 0 && v < 24 * 60;
  if (!isOwner(owner)) throw bad('owner is missing');
  if (!minute(startMinute) || !minute(endMinute) || startMinute === endMinute) {
    throw bad('startMinute and endMinute must be two different minutes of the day');
  }
  if ((endMinute - startMinute + 24 * 60) % (24 * 60) > MAX_SCHEDULE_MINUTES) throw bad('a scheduled recording can be 6 hours at most');
  if (!isInt(days) || days < 0 || days > 365) throw bad('days must be an integer from 0 (every day) to 365');
  if (typeof tz !== 'string' || !tz || tz.length > 64) throw bad('tz must name a time zone');
  try {
    wallClock(tz, 0);
  } catch {
    throw bad('tz is not a known time zone');
  }
  return { owner, startMinute, endMinute, tz, days };
}
