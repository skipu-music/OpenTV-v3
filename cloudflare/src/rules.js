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
