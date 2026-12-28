// The one object that knows every recording and keeps the running ones going. An "alarm" wakes it every few
// seconds: it looks at the channel's playlist, has a Shard fetch the new pieces, and notes where they went.
// The jobs, the timer rules and the answers are the same as server/server.py, so the app works with both.

import { DurableObject } from 'cloudflare:workers';
import { isPlaylist, ivForSequence, parsePlaylist, pickVariant, sniff, startSequence } from './hls.js';
import { MAX_SCHEDULES, decide, inBreak, nextWindow, setting, stopDue } from './rules.js';
import { USER_AGENT } from './shard.js';

const RUNNING = new Set(['starting', 'recording']);
const MAX_PLAYLIST = 2 * 1024 * 1024;
const PIECES_PER_ROUND = 6;
const ROUND_BUDGET_MS = 20_000;
const ALARM_WAIT_MS = 5000; // a slow channel must not hold back the other one
const CANNOT = 'This kind of stream cannot be recorded on the server. Record it on this phone instead';

export function readConfig(env) {
  return {
    awayMs: setting(env, 'AWAY_LIMIT_SECONDS', 1800, 1) * 1000,
    maxJobMs: setting(env, 'MAX_JOB_SECONDS', 21600, 1) * 1000,
    maxRunning: setting(env, 'MAX_RUNNING', 2, 1),
    maxJobs: setting(env, 'MAX_JOBS', 30, 1),
    retentionMs: setting(env, 'RETENTION_HOURS', 72) * 3600_000,
    noDataMs: setting(env, 'NO_DATA_SECONDS', 90, 1) * 1000,
    startTimeoutMs: setting(env, 'START_TIMEOUT_SECONDS', 45, 1) * 1000,
    // A scheduled recording that gets nothing is tried again, while its time lasts.
    scheduleRetryMs: setting(env, 'SCHEDULE_RETRY_SECONDS', 120, 1) * 1000,
    scheduleTries: setting(env, 'SCHEDULE_TRIES', 3, 1),
    // A live stream runs behind the clock: a scheduled recording goes on this long after its end time.
    schedulePadMs: setting(env, 'SCHEDULE_END_PAD_SECONDS', 60) * 1000,
    // The free plan stores 5 GB in the whole account. Stay a little below it.
    quota: setting(env, 'QUOTA_BYTES', 4_700_000_000),
    minFree: setting(env, 'MIN_FREE_BYTES', 100_000_000),
    // One Durable Object holds at most 1 GB on the free plan.
    shardLimit: setting(env, 'SHARD_LIMIT_BYTES', 800_000_000, 1),
  };
}

const reply = (status, body) => ({ status, body });
const failure = (status, error, detail) => reply(status, detail ? { error, detail } : { error });
const noSuchJob = () => failure(404, 'not_found', 'no such job');
const noSuchSchedule = () => failure(404, 'not_found', 'no such schedule');
const randomId = () => btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(16))))
  .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');

export class Hub extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.cfg = readConfig(env);
    this.sql = ctx.storage.sql;
    this.sql.exec('CREATE TABLE IF NOT EXISTS jobs (id TEXT PRIMARY KEY, data TEXT NOT NULL)');
    // Where each piece begins (in time and in the file), so that "stop" with keepMs can cut the recording there.
    this.sql.exec('CREATE TABLE IF NOT EXISTS marks (job TEXT NOT NULL, ms INTEGER NOT NULL, off INTEGER NOT NULL, PRIMARY KEY (job, ms, off)) WITHOUT ROWID');
    this.jobs = new Map(this.sql.exec('SELECT data FROM jobs').toArray().map((r) => {
      const job = JSON.parse(r.data);
      return [job.id, job];
    }));
    this.sql.exec('CREATE TABLE IF NOT EXISTS schedules (id TEXT PRIMARY KEY, data TEXT NOT NULL)');
    this.schedules = new Map(this.sql.exec('SELECT data FROM schedules').toArray().map((r) => {
      const s = JSON.parse(r.data);
      return [s.id, s];
    }));
    this.live = new Map(); // memory only: what is in flight for each job
    this.inAlarm = false;
  }

  // ---- what the app asks ---------------------------------------------------------------------------------

  info() {
    this.wake();
    const used = this.used();
    return {
      version: 1,
      jobs: this.jobs.size,
      running: this.running().length,
      maxRunning: this.cfg.maxRunning,
      freeBytes: Math.max(0, this.cfg.quota - used),
      awayLimitMs: this.cfg.awayMs,
      totalBytes: this.cfg.quota,
      usedBytes: used,
    };
  }

  list() {
    this.wake();
    const jobs = [...this.jobs.values()].filter((j) => !j.deleted).sort((a, b) => b.createdAtMs - a.createdAtMs);
    return { jobs: jobs.map((j) => this.toJson(j)) };
  }

  /** Asking about a job is also the sign that the phone is still there. */
  get(id) {
    const job = this.find(id);
    if (!job) return noSuchJob();
    if (RUNNING.has(job.state)) job.lastBeatMs = Date.now();
    this.wake();
    return reply(200, this.toJson(job));
  }

  async create({ url, quality, height, name, channelId, plan }, extra = {}) {
    await this.prune(this.cfg.maxJobs - 1);
    // (no waiting between this check and adding the job, so two requests cannot both get the last place)
    if (this.running().length >= this.cfg.maxRunning) {
      return failure(429, 'busy', `already recording ${this.cfg.maxRunning} channel(s)`);
    }
    if (this.cfg.quota - this.used() < this.cfg.minFree) return failure(507, 'disk_full', 'the server storage is full');
    const id = randomId();
    const now = Date.now();
    const job = {
      id, name, channelId, quality, height,
      stopAfterMs: plan.stopAfterMs, breaks: plan.breaks,
      state: 'starting', reason: null, detail: null,
      createdAtMs: now, startedAtMs: null, endedAtMs: null,
      lastBeatMs: now, lastDataMs: 0, seenData: false,
      durationMs: 0, timelineMs: 0, skippedMs: 0, bytes: 0, extension: null, parts: [],
      // The stream's address is kept only while the job records, and is never sent back.
      url, mediaUrl: null, mapId: null, nextSeq: -1,
      paused: false, stopReason: null, keepMs: null, lateTrim: false, failDetail: null,
      // a scheduled recording also ends at a fixed moment, and belongs to the phone that made the schedule
      scheduleId: extra.scheduleId ?? '', owner: extra.owner ?? '', endAtMs: extra.endAtMs ?? 0,
    };
    this.jobs.set(id, job);
    this.save(job);
    await this.arm(now);
    return reply(201, this.toJson(job));
  }

  setPaused(id, paused) {
    const job = this.find(id);
    if (!job) return noSuchJob();
    if (RUNNING.has(job.state)) {
      job.lastBeatMs = Date.now();
      job.paused = paused;
      this.save(job);
    }
    this.wake();
    return reply(200, this.toJson(job));
  }

  async stop(id, keepMs) {
    const job = this.find(id);
    if (!job) return noSuchJob();
    if (RUNNING.has(job.state)) {
      job.lastBeatMs = Date.now();
      // The phone is back: the viewer's stop wins over "the phone went away".
      if (!job.stopReason || job.stopReason === 'PHONE_AWAY') {
        job.stopReason = 'USER';
        job.keepMs = keepMs;
      }
      this.save(job);
      await this.end(job);
    } else if (job.state === 'done' && job.reason === 'PHONE_AWAY' && !job.lateTrim && this.canTrim(job, keepMs)) {
      // Stop was pressed while the phone was offline, and got through only after the server had given up waiting:
      // cut the recording back to where the viewer stopped (once).
      job.lateTrim = true;
      const note = await this.trim(job, keepMs);
      job.reason = 'USER';
      job.detail = note;
      this.save(job);
    }
    return job.deleted ? noSuchJob() : reply(200, this.toJson(job));
  }

  async remove(id) {
    const job = this.find(id);
    if (!job) return noSuchJob();
    if (RUNNING.has(job.state)) job.stopReason = 'USER';
    return (await this.destroy(job)) ? reply(204, null) : failure(500, 'internal', 'could not delete; try again');
  }

  /** What is needed to send the file: its size and the shelves it lies on. */
  file(id) {
    const job = this.find(id);
    if (!job) return noSuchJob();
    if (RUNNING.has(job.state)) {
      job.lastBeatMs = Date.now();
      this.wake();
      if (job.bytes <= 0) return reply(416, { error: 'range_not_satisfiable' });
    } else if (job.state !== 'done' || job.bytes <= 0) {
      return failure(404, 'not_found', 'this job has no file');
    }
    return reply(200, {
      size: job.bytes,
      name: job.name,
      createdAtMs: job.createdAtMs,
      extension: job.extension || 'ts',
      parts: job.parts.map((p) => ({ idx: p.idx, start: p.start, bytes: p.bytes })),
    });
  }

  // ---- daily schedules -----------------------------------------------------------------------------------

  listSchedules() {
    this.wake();
    const all = [...this.schedules.values()].sort((a, b) => a.startMinute - b.startMinute || a.createdAtMs - b.createdAtMs);
    return { schedules: all.map((s) => this.toSchedule(s)) };
  }

  async createSchedule(req) {
    if (this.schedules.size >= MAX_SCHEDULES) {
      return failure(429, 'too_many_schedules', `there can be ${MAX_SCHEDULES} schedules at most`);
    }
    const s = {
      id: randomId(), ...req, enabled: true, createdAtMs: Date.now(),
      runsLeft: req.days > 0 ? req.days : null,
      window: null, doneStartMs: 0, lastStartMs: 0, lastNote: null,
    };
    this.schedules.set(s.id, s);
    this.saveSchedule(s);
    await this.arm(Date.now() + 100);
    return reply(201, this.toSchedule(s));
  }

  async enableSchedule(id, on) {
    const s = this.schedules.get(id);
    if (!s) return noSuchSchedule();
    s.enabled = on;
    if (on && s.runsLeft === 0) s.runsLeft = s.days; // a finished "for some days" schedule starts counting again
    // (a recording that is running now carries on; it is stopped with its own Stop button)
    if (!on && s.window && !this.isRunning(s.window.jobId)) s.window = null;
    this.saveSchedule(s);
    await this.arm(Date.now() + 100);
    return reply(200, this.toSchedule(s));
  }

  removeSchedule(id) {
    if (!this.schedules.delete(id)) return noSuchSchedule();
    this.sql.exec('DELETE FROM schedules WHERE id = ?', id);
    return reply(204, null);
  }

  /** Another install of the app (a new phone, a reinstall) asks for the recordings of this schedule from now on. */
  takeSchedule(id, owner) {
    const s = this.schedules.get(id);
    if (!s) return noSuchSchedule();
    s.owner = owner;
    this.saveSchedule(s);
    for (const job of this.jobs.values()) {
      if (job.scheduleId === id && !job.deleted) {
        job.owner = owner;
        this.save(job);
      }
    }
    return reply(200, this.toSchedule(s));
  }

  isRunning(jobId) {
    const job = jobId ? this.find(jobId) : null;
    return !!job && RUNNING.has(job.state);
  }

  /** Starts what is due, tries again what gave nothing, and closes the windows that are over. */
  async runSchedules() {
    for (const s of [...this.schedules.values()]) {
      try {
        if (s.enabled) await this.runSchedule(s);
      } catch (e) {
        console.log(`schedule error (${e?.name})`);
      }
    }
  }

  async runSchedule(s) {
    const now = Date.now();
    if (!s.window) {
      const next = nextWindow(s, now);
      if (!next || next.startMs > now) return;
      s.window = { ...next, tries: 0, jobId: null, retryAtMs: 0 };
    }
    const w = s.window;
    if (w.jobId) {
      const job = this.find(w.jobId);
      if (job && RUNNING.has(job.state)) return;
      if (job && job.state === 'failed' && this.mayRetry(w)) {
        s.lastNote = job.detail;
        await this.destroy(job);
        w.jobId = null;
        w.retryAtMs = Date.now() + this.cfg.scheduleRetryMs;
        this.saveSchedule(s);
        return;
      }
      // done, failed for good, or already brought to the phone and deleted
      return this.closeWindow(s, job?.state === 'failed' ? job.detail : null);
    }
    if (now >= w.endMs) return this.closeWindow(s, s.lastNote || 'The time passed before the recording could start');
    if (w.retryAtMs > now) return;
    w.tries++;
    s.lastStartMs = w.startMs;
    const urls = [s.url, ...(s.altUrls ?? [])];
    const url = urls[(w.tries - 1) % urls.length];
    const r = await this.create(
      { url, quality: s.quality, height: s.height, name: s.name, channelId: s.channelId, plan: { stopAfterMs: 0, breaks: [] } },
      { scheduleId: s.id, owner: s.owner, endAtMs: w.endMs + this.cfg.schedulePadMs },
    );
    // (the viewer may have turned it off or deleted it meanwhile)
    if (!this.schedules.has(s.id)) return;
    if (r.status === 201) {
      w.jobId = r.body.id;
      s.lastNote = null;
    } else {
      s.lastNote = r.body.error === 'busy' ? 'Two other recordings were already running' : 'The server storage was full';
      if (!this.mayRetry(w)) return this.closeWindow(s, s.lastNote);
      w.retryAtMs = Date.now() + this.cfg.scheduleRetryMs;
    }
    this.saveSchedule(s);
  }

  mayRetry(w) {
    return w.tries < this.cfg.scheduleTries && Date.now() + this.cfg.scheduleRetryMs < w.endMs;
  }

  closeWindow(s, note) {
    s.doneStartMs = s.window.startMs;
    s.window = null;
    s.lastNote = note;
    if (s.runsLeft !== null) {
      s.runsLeft = Math.max(0, s.runsLeft - 1);
      if (s.runsLeft === 0) s.enabled = false;
    }
    this.saveSchedule(s);
  }

  /** When the alarm has to look at this schedule next (Infinity: not until something else wakes it). */
  dueAt(s) {
    if (!s.enabled) return Infinity;
    const now = Date.now();
    const w = s.window;
    if (w) {
      if (w.jobId) return this.isRunning(w.jobId) ? Infinity : now;
      return Math.min(w.retryAtMs || now, w.endMs);
    }
    const next = nextWindow(s, now);
    return next ? Math.max(next.startMs, now) : Infinity;
  }

  saveSchedule(s) {
    if (!this.schedules.has(s.id)) return;
    this.sql.exec('INSERT OR REPLACE INTO schedules (id, data) VALUES (?, ?)', s.id, JSON.stringify(s));
  }

  toSchedule(s) {
    // (the stream's address is never sent back)
    const running = s.window && this.isRunning(s.window.jobId);
    const next = s.enabled ? (running ? s.window : nextWindow(s, Date.now())) : null;
    return {
      id: s.id,
      owner: s.owner,
      name: s.name,
      channelId: s.channelId,
      startMinute: s.startMinute,
      endMinute: s.endMinute,
      tz: s.tz,
      days: s.days,
      runsLeft: s.runsLeft,
      enabled: s.enabled,
      recording: !!running,
      nextStartMs: next ? next.startMs : null,
      lastStartMs: s.lastStartMs || null,
      lastNote: s.lastNote,
    };
  }

  // ---- the recording loop --------------------------------------------------------------------------------

  async alarm() {
    this.inAlarm = true;
    try {
      await this.runSchedules();
      let timer;
      await Promise.race([
        Promise.all(this.running().map((job) => this.step(job))),
        new Promise((resolve) => { timer = setTimeout(resolve, ALARM_WAIT_MS); }),
      ]);
      clearTimeout(timer);
      await this.prune(this.cfg.maxJobs);
    } catch (e) {
      console.log(`alarm error (${e?.name})`);
    } finally {
      this.inAlarm = false;
      await this.schedule();
    }
  }

  async step(job) {
    const rt = this.runtime(job.id);
    if (rt.ending || rt.round) return; // still busy from the last alarm
    rt.round = this.round(job, rt)
      .then(() => { rt.errors = 0; })
      .catch((e) => {
        console.log(`job ${job.id} error (${e?.name})`);
        rt.nextAt = Date.now() + 3000;
        if (++rt.errors >= 5) {
          job.failDetail = 'Internal error while recording';
          job.stopReason ??= 'ERROR';
        }
      })
      .finally(() => { rt.round = null; });
    await rt.round;
    if (job.stopReason && !job.deleted && RUNNING.has(job.state)) await this.end(job);
  }

  /** One look at the channel: fetch what is new. It only ever sets job.stopReason; [end] does the finishing. */
  async round(job, rt) {
    rt.nextAt = Date.now() + 3000;
    if (job.stopReason) return;
    const limit = job.stopAfterMs > this.cfg.maxJobMs ? job.stopAfterMs + 60_000 : this.cfg.maxJobMs;
    if (job.endAtMs && Date.now() >= job.endAtMs) job.stopReason = 'TIMER';
    else if (job.stopAfterMs <= 0 && !job.endAtMs && Date.now() - job.lastBeatMs > this.cfg.awayMs) job.stopReason = 'PHONE_AWAY';
    else if (job.durationMs >= limit) job.stopReason = 'TIME_LIMIT';
    else if (stopDue(job.stopAfterMs, job.timelineMs)) job.stopReason = 'TIMER';
    if (job.stopReason) return;

    const before = job.lastDataMs;
    const media = await this.playlist(job, rt);
    if (media) await this.follow(job, rt, media);

    // Nothing new: has the channel gone quiet for too long?
    if (!job.stopReason && job.lastDataMs === before) {
      if (!job.seenData && Date.now() - job.createdAtMs > this.cfg.startTimeoutMs) job.stopReason = 'START_TIMEOUT';
      else if (job.seenData && Date.now() - job.lastDataMs > this.cfg.noDataMs) job.stopReason = 'NO_DATA';
    }
  }

  async follow(job, rt, media) {
    if (media.segments.some((s) => s.key?.unsupported)) {
      job.failDetail = 'This channel is protected (DRM), so it cannot be recorded';
      job.stopReason ??= 'START_FAIL';
      return;
    }
    const first = media.mediaSequence;
    const end = first + media.segments.length;
    if (job.nextSeq < 0) job.nextSeq = media.ended ? first : startSequence(media);
    else if (!media.ended && job.nextSeq > end) job.nextSeq = first; // the channel started counting again
    else if (job.nextSeq < first) job.nextSeq = first; // we fell behind; what left the playlist is gone

    const deadline = Date.now() + ROUND_BUDGET_MS;
    let fetched = 0;
    let waiting = false;
    for (const seg of media.segments) {
      if (seg.sequence < job.nextSeq) continue;
      if (job.stopReason || job.deleted) break;
      if (fetched >= PIECES_PER_ROUND || Date.now() > deadline) break;
      if (job.paused && media.ended) { job.lastDataMs = Date.now(); waiting = true; break; } // a film waits for Resume
      let action = decide(job, job.timelineMs, seg.durationMs);
      if (action === 'keep' && job.paused) action = 'skip';
      if (action === 'stop') { job.stopReason = 'TIMER'; break; }
      if (action === 'skip') {
        this.advance(job, seg);
        job.skippedMs += seg.durationMs;
        this.save(job);
        continue;
      }
      if (this.used() >= this.cfg.quota) { job.stopReason = 'DISK_FULL'; break; }
      if (!(await this.record(job, rt, seg))) { waiting = true; break; }
      fetched++;
    }
    if (!job.stopReason && media.ended && job.nextSeq >= end) job.stopReason = 'ENDED';
    if (!job.stopReason && stopDue(job.stopAfterMs, job.timelineMs)) job.stopReason = 'TIMER';

    const behind = !waiting && job.nextSeq < end;
    const pace = Math.min(5000, Math.max(1500, media.targetDuration * 500));
    rt.nextAt = Date.now() + (behind ? 100 : pace);
  }

  /** The piece is dealt with (kept or left out): move the recording's clock past it. */
  advance(job, seg) {
    job.timelineMs += seg.durationMs;
    job.nextSeq = seg.sequence + 1;
    job.lastDataMs = Date.now();
    job.seenData = true;
    if (job.state === 'starting') {
      job.state = 'recording';
      job.startedAtMs = Date.now();
    }
  }

  /** Stores one piece. False = try it again next time. */
  async record(job, rt, seg) {
    let key = null;
    let iv = null;
    if (seg.key) {
      key = await this.key(rt, seg.key.uri);
      if (!key) return this.failed(job, rt, seg, 0);
      iv = seg.key.iv ?? ivForSequence(seg.sequence);
    }
    const map = seg.map;
    const mapId = map ? `${map.url} ${map.offset} ${map.length}` : null;
    if (map && mapId !== job.mapId) {
      // The header of fragmented MP4 comes before its pieces.
      const r = await this.piece(job, { url: map.url, offset: map.offset, length: map.length, key: seg.key?.iv ? key : null, iv: seg.key?.iv ?? null });
      if (!r.ok) return this.failed(job, rt, seg, r.status, r.full);
      job.mapId = mapId;
    }
    const off = job.bytes;
    const r = await this.piece(job, { url: seg.url, offset: seg.offset, length: seg.length, key, iv });
    if (!r.ok) return this.failed(job, rt, seg, r.status, r.full);
    rt.tries = 0;
    this.sql.exec('INSERT OR IGNORE INTO marks (job, ms, off) VALUES (?, ?, ?)', job.id, job.durationMs, off);
    job.durationMs += seg.durationMs;
    this.advance(job, seg);
    this.save(job);
    return true;
  }

  failed(job, rt, seg, status, full) {
    if (full) {
      job.stopReason ??= 'DISK_FULL';
      return false;
    }
    job.failDetail = status > 0 ? `The channel answered with an error (HTTP ${status})` : 'The channel could not be read';
    const gone = status >= 400 && status < 500 && status !== 408 && status !== 429;
    if (!gone && ++rt.tries < 3) return false;
    // Give up on this piece and carry on: a short gap is better than a stopped recording.
    rt.tries = 0;
    job.timelineMs += seg.durationMs;
    job.nextSeq = seg.sequence + 1;
    this.save(job);
    return true;
  }

  /** Has a Shard fetch [what] and put it at the end of the recording. */
  async piece(job, what) {
    let part = job.parts[job.parts.length - 1];
    if (!part || part.bytes >= this.cfg.shardLimit) {
      part = { idx: job.parts.length, start: job.bytes, bytes: 0 };
      job.parts.push(part);
      this.save(job);
    }
    const r = await this.shard(job.id, part.idx).append({ ...what, at: part.bytes });
    if (r.ok) {
      part.bytes += r.length;
      job.bytes += r.length;
      job.extension ??= sniff(r.head, what.url);
    }
    return r;
  }

  async key(rt, uri) {
    const known = rt.keys.get(uri);
    if (known) return known;
    try {
      const res = await fetch(uri, { headers: { 'User-Agent': USER_AGENT }, signal: AbortSignal.timeout(10_000) });
      if (!res.ok || Number(res.headers.get('content-length') || 0) > 1024) {
        await res.body?.cancel();
        return null;
      }
      const key = new Uint8Array(await res.arrayBuffer());
      if (key.byteLength !== 16) return null;
      if (rt.keys.size > 8) rt.keys.clear();
      rt.keys.set(uri, key);
      return key;
    } catch {
      return null;
    }
  }

  /** The channel's list of pieces right now, or null (the reason is noted on the job). */
  async playlist(job, rt) {
    const fail = (detail, permanent) => {
      job.failDetail = detail;
      rt.listFails++;
      if (permanent || (!job.seenData && rt.listFails >= 3)) job.stopReason ??= 'START_FAIL';
      // An address picked from a master playlist can expire: ask the master again.
      else if (job.mediaUrl && rt.listFails >= 3) { job.mediaUrl = null; rt.listFails = 0; }
      return null;
    };
    let got = await fetchPlaylist(job.mediaUrl || job.url);
    if (!got.ok) return fail(got.detail, got.permanent);
    let list = parsePlaylist(got.text, got.url);
    if (list.master) {
      const pictures = list.variants.filter((v) => !v.audioOnly);
      const chosen = pickVariant(pictures.filter((v) => !v.separateAudio), job.quality, job.height);
      if (!chosen) {
        return fail(pictures.length
          ? 'This channel sends its sound separately, which this server cannot record'
          : CANNOT, true);
      }
      job.mediaUrl = chosen.url;
      got = await fetchPlaylist(chosen.url);
      if (!got.ok) return fail(got.detail, got.permanent);
      list = parsePlaylist(got.text, got.url);
      if (list.master) return fail(CANNOT, true);
    }
    rt.listFails = 0;
    return list;
  }

  // ---- finishing, cutting, deleting ----------------------------------------------------------------------

  end(job) {
    const rt = this.runtime(job.id);
    rt.ending ??= this.finalize(job, rt).finally(() => { rt.ending = null; });
    return rt.ending;
  }

  async finalize(job, rt) {
    await rt.round; // let the piece that is on its way arrive (round never rejects and never calls end)
    if (!RUNNING.has(job.state) || job.deleted) return;
    let reason = job.stopReason || 'ERROR';
    let note = null;
    if (reason === 'USER' && this.canTrim(job, job.keepMs)) note = await this.trim(job, job.keepMs);
    if (job.deleted) return;
    job.endedAtMs = Date.now();
    if (job.bytes > 0) {
      job.state = 'done';
      job.reason = { START_TIMEOUT: 'NO_DATA', START_FAIL: 'ERROR' }[reason] ?? reason;
      job.detail = note ?? {
        PHONE_AWAY: 'The phone was offline for too long',
        NO_DATA: 'The channel stopped sending data',
        DISK_FULL: 'The server ran out of storage space',
        TIME_LIMIT: 'Reached the maximum recording length',
        TIMER: 'Stopped at the time you set',
        ERROR: job.failDetail || 'The recording was interrupted by an error',
      }[job.reason] ?? null;
    } else {
      job.state = 'failed';
      const silent = `The channel did not send any data within ${Math.round(this.cfg.startTimeoutMs / 1000)} seconds`;
      [job.reason, job.detail] = {
        USER: ['NO_DATA', 'Stopped before the channel sent any data'],
        PHONE_AWAY: ['NO_DATA', 'The phone went away before the channel sent any data'],
        ENDED: ['NO_DATA', 'The stream ended without sending any data'],
        NO_DATA: ['NO_DATA', silent],
        START_TIMEOUT: ['NO_DATA', job.failDetail || silent],
        TIMER: ['NO_DATA', 'The stop time came before the channel sent any data'],
        DISK_FULL: ['ERROR', 'The server storage is full'],
      }[reason] ?? ['ERROR', job.failDetail || 'The recording could not be started'];
      if (job.seenData && ['USER', 'TIMER', 'ENDED', 'PHONE_AWAY'].includes(reason)) {
        job.reason = 'NO_DATA';
        job.detail = 'Nothing was recorded: the whole time was a break or a pause';
      }
    }
    job.url = null;
    job.mediaUrl = null;
    job.mapId = null;
    job.paused = false;
    rt.keys.clear();
    this.save(job);
  }

  /** A recording with parts left out cannot be cut by "keep this many ms": its clock is not the file's. */
  canTrim(job, keepMs) {
    return !!keepMs && job.bytes > 0 && job.skippedMs === 0 && keepMs < job.durationMs;
  }

  /** Cuts the recording after the piece that reaches [keepMs]. Returns null, or a note when that did not work. */
  async trim(job, keepMs) {
    const cut = this.sql.exec('SELECT ms, off FROM marks WHERE job = ? AND ms >= ? ORDER BY ms, off LIMIT 1', job.id, keepMs).toArray()[0];
    if (!cut || cut.off <= 0 || cut.off >= job.bytes) return null;
    try {
      for (const part of job.parts) {
        if (part.start >= cut.off) await this.shard(job.id, part.idx).wipe();
        else if (part.start + part.bytes > cut.off) await this.shard(job.id, part.idx).truncate(cut.off - part.start);
      }
    } catch {
      return 'Could not trim the recording; the full recording was kept';
    }
    job.parts = job.parts.filter((p) => p.start < cut.off);
    for (const part of job.parts) part.bytes = Math.min(part.bytes, cut.off - part.start);
    job.bytes = cut.off;
    job.durationMs = cut.ms;
    this.sql.exec('DELETE FROM marks WHERE job = ? AND off >= ?', job.id, cut.off);
    this.save(job);
    return null;
  }

  /** Removes a job and frees its storage. False when the storage could not be freed (the job stays listed). */
  async destroy(job) {
    if (job.deleted) return true;
    job.deleted = true;
    const rt = this.runtime(job.id);
    await rt.round;
    await rt.ending;
    try {
      for (const part of job.parts) await this.shard(job.id, part.idx).wipe();
    } catch (e) {
      console.log(`job ${job.id} could not be wiped (${e?.name})`);
      job.deleted = false;
      return false;
    }
    this.sql.exec('DELETE FROM marks WHERE job = ?', job.id);
    this.sql.exec('DELETE FROM jobs WHERE id = ?', job.id);
    this.jobs.delete(job.id);
    this.live.delete(job.id);
    return true;
  }

  /** Drops finished jobs that are older than the retention time, then the oldest ones beyond [limit]. */
  async prune(limit) {
    const age = (j) => j.endedAtMs || j.createdAtMs;
    const finished = [...this.jobs.values()].filter((j) => !RUNNING.has(j.state) && !j.deleted).sort((a, b) => age(a) - age(b));
    const doomed = finished.filter((j) => Date.now() - age(j) > this.cfg.retentionMs);
    let extra = this.jobs.size - doomed.length - limit;
    for (const job of finished) {
      if (extra <= 0) break;
      if (!doomed.includes(job)) {
        doomed.push(job);
        extra--;
      }
    }
    for (const job of doomed) await this.destroy(job);
  }

  // ---- small things --------------------------------------------------------------------------------------

  find(id) {
    const job = this.jobs.get(id);
    return job && !job.deleted ? job : null;
  }

  running() {
    return [...this.jobs.values()].filter((j) => RUNNING.has(j.state) && !j.deleted);
  }

  used() {
    let total = 0;
    for (const job of this.jobs.values()) total += job.bytes;
    return total;
  }

  runtime(id) {
    let rt = this.live.get(id);
    if (!rt) {
      rt = { round: null, ending: null, nextAt: 0, tries: 0, listFails: 0, errors: 0, keys: new Map() };
      this.live.set(id, rt);
    }
    return rt;
  }

  shard(jobId, idx) {
    return this.env.SHARD.get(this.env.SHARD.idFromName(`${jobId}:${idx}`));
  }

  save(job) {
    if (job.deleted) return;
    this.sql.exec('INSERT OR REPLACE INTO jobs (id, data) VALUES (?, ?)', job.id, JSON.stringify(job));
  }

  /** Makes sure a recording that should be running has its alarm (in case one was ever lost). */
  wake() {
    if (this.inAlarm) return;
    if (this.running().length) {
      this.ctx.waitUntil(this.ctx.storage.getAlarm().then((at) => {
        if (at === null || at > Date.now() + 60_000) return this.ctx.storage.setAlarm(Date.now() + 1000);
      }));
      return;
    }
    const due = Math.min(Infinity, ...[...this.schedules.values()].map((s) => this.dueAt(s)));
    if (due !== Infinity) this.ctx.waitUntil(this.arm(Math.max(due, Date.now() + 1000)));
  }

  async arm(at) {
    const current = await this.ctx.storage.getAlarm();
    if (current === null || at < current) await this.ctx.storage.setAlarm(at);
  }

  async schedule() {
    let at = Infinity;
    for (const job of this.jobs.values()) {
      if (job.deleted) continue;
      at = Math.min(at, RUNNING.has(job.state)
        ? this.runtime(job.id).nextAt
        : (job.endedAtMs || job.createdAtMs) + this.cfg.retentionMs + 1000);
    }
    for (const s of this.schedules.values()) at = Math.min(at, this.dueAt(s));
    if (at !== Infinity) await this.arm(Math.max(at, Date.now() + 100));
  }

  toJson(job) {
    const running = RUNNING.has(job.state);
    // a recording with its own stop time ends then, phone or no phone
    const stopAfterMs = job.endAtMs ? Math.max(1, job.endAtMs - job.createdAtMs) : job.stopAfterMs;
    const timed = stopAfterMs > 0;
    return {
      id: job.id,
      state: job.state,
      reason: job.reason,
      detail: job.detail,
      name: job.name,
      channelId: job.channelId,
      createdAtMs: job.createdAtMs,
      startedAtMs: job.startedAtMs,
      endedAtMs: job.endedAtMs,
      durationMs: job.durationMs,
      bytes: job.bytes,
      awayLimitMs: timed ? 0 : this.cfg.awayMs,
      awayLeftMs: running && !timed ? Math.max(0, this.cfg.awayMs - (Date.now() - job.lastBeatMs)) : null,
      extension: job.extension || 'ts',
      // The file is only ever cut shorter, never rewritten, so what a phone already has stays good.
      fileRev: 0,
      stopAfterMs,
      scheduleId: job.scheduleId ?? '',
      owner: job.owner ?? '',
      elapsedMs: running ? job.timelineMs : 0,
      paused: running && job.paused,
      onBreak: running && inBreak(job.breaks, job.timelineMs),
    };
  }
}

/** A playlist as text, with the address it really came from. Gives up early on anything that is not one. */
async function fetchPlaylist(url) {
  try {
    const res = await fetch(url, { headers: { 'User-Agent': USER_AGENT }, redirect: 'follow', signal: AbortSignal.timeout(10_000) });
    if (!res.ok) {
      await res.body?.cancel();
      return { ok: false, detail: `The channel answered with an error (HTTP ${res.status})` };
    }
    const media = /^(video|audio)\//i.test(res.headers.get('content-type') || '') &&
      !/mpegurl/i.test(res.headers.get('content-type') || '');
    const decoder = new TextDecoder();
    let text = '';
    let size = 0;
    let checked = false;
    for await (const chunk of res.body ?? []) {
      size += chunk.byteLength;
      text += decoder.decode(chunk, { stream: true });
      if (!checked && text.length >= 64) {
        // (leaving the loop cancels the download: a direct stream never ends by itself)
        if (!isPlaylist(text)) return { ok: false, detail: CANNOT, permanent: media || chunk[0] === 0x47 };
        checked = true;
      }
      if (size > MAX_PLAYLIST) return { ok: false, detail: CANNOT, permanent: true };
    }
    text += decoder.decode();
    if (!isPlaylist(text)) return { ok: false, detail: CANNOT, permanent: media };
    return { ok: true, text, url: res.url || url };
  } catch {
    return { ok: false, detail: 'The channel could not be reached from the server' };
  }
}
