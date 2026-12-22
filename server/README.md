# OpenTV recorder (server)

A tiny recording service for the OpenTV Android app. The phone starts a job with a live stream address
(HLS `.m3u8` or a direct `.ts`); the server records it with `ffmpeg -c copy` (no re-encode) into one
MPEG-TS file. While the phone is online it sends a heartbeat (`GET /jobs/{id}`); if the phone goes
offline the server keeps recording; a job **without a stop time** stops by itself after 30 minutes without a
heartbeat (keeping the file), a job **with a stop time** is never given up on because the phone is away: it ends exactly
at that time. The phone downloads the file (HTTP Range resume) *while it is still being recorded*, whenever it is
online, and deletes the job at the end.

Python 3.11+ standard library only (no pip packages) plus `ffmpeg`/`ffprobe` on `PATH`.
Files: `server.py`, `Dockerfile`, `.dockerignore`, `keepalive.gs`, `tests/test_server.py`;
the Render Blueprint is `../render.yaml` (repo root).

## Environment variables

| Variable | Default | Meaning |
|---|---|---|
| `ACCESS_CODE` | none, **required** | Shared secret, at least 16 characters. The server refuses to start without it. Clients send `Authorization: Bearer <ACCESS_CODE>`. Never commit it. |
| `PORT` | `10000` | Listen port (Render sets it). Binds `0.0.0.0`. |
| `DATA_DIR` | `/tmp/opentv-recordings` | One sub-directory per job (`job.json`, `rec.ts`). |
| `AWAY_LIMIT_SECONDS` | `1800` | Stop with `PHONE_AWAY` after this long without a heartbeat (only jobs without a stop time, see `stopAfterMs`). |
| `MAX_JOB_SECONDS` | `21600` | Hard limit per recording (`TIME_LIMIT`). |
| `MIN_FREE_MB` | `300` | Below this free disk: new jobs get `507 disk_full`, running jobs stop with `DISK_FULL`. |
| `RETENTION_HOURS` | `72` | Finished jobs older than this are deleted (at most 30 jobs are kept). |
| `MAX_RUNNING` | `2` | Parallel recordings; more get `429 busy`. |
| `ALLOW_PRIVATE_URLS` | unset | **TEST ONLY.** `1` disables the private-address (SSRF) check. Never set it in production. |

Advanced tuning (the defaults are the documented behaviour; the test suite lowers some): `MAX_JOBS` (30),
`START_TIMEOUT_SECONDS` (45: no bytes at all -> job `failed`), `NO_DATA_SECONDS` (90: no new bytes ->
stop with `NO_DATA`), `RELAUNCH_DELAY_SECONDS` (3).

## Deploy on Render (Blueprint)

1. Push the repo (it contains `render.yaml` at its root and this `server/` directory) to GitHub/GitLab.
2. Render dashboard: **New +** > **Blueprint** > pick the repository (branch with `render.yaml`) > **Apply**.
3. When prompted for `ACCESS_CODE`, enter a random secret of 16+ characters
   (e.g. `openssl rand -base64 24`) and keep it for the app settings. `sync: false` means the value is
   only asked for on first creation and is never stored in the repo. To change it later, edit the env var in
   the service's *Environment* tab (Blueprint updates do not ask again).
4. Wait for the first deploy (Docker build installs ffmpeg, a few minutes). The service URL is shown on the
   service page, like `https://opentv-recorder-xxxx.onrender.com`.

The Blueprint creates one `web` service: `runtime: docker`, `plan: free`, `region: singapore`,
`dockerfilePath: ./server/Dockerfile`, `dockerContext: ./server`, `healthCheckPath: /ping`. A `buildFilter`
limits auto-deploys to commits touching `server/**`, because every deploy restarts the service and wipes
the recordings (commits that only change the Android app must not trigger one).

## Verify

```sh
URL=https://YOUR-SERVICE.onrender.com
curl -i $URL/ping                                   # 200, body: ok  (no auth)
curl -H "Authorization: Bearer $ACCESS_CODE" $URL/info
# {"version":1,"jobs":0,"running":0,"maxRunning":2,"freeBytes":...,"awayLimitMs":1800000}
curl -i $URL/info                                   # 401 {"error":"unauthorized"}
```

Optional end-to-end check with any public HLS/TS stream you are allowed to record:

```sh
H="Authorization: Bearer $ACCESS_CODE"
curl -H "$H" -X POST $URL/jobs -d '{"url":"https://example.com/live.m3u8","quality":"SAME","height":720,"name":"Test","channelId":"t"}'
curl -H "$H" $URL/jobs/<id>                          # heartbeat + status
curl -H "$H" -X POST $URL/jobs/<id>/stop -d '{"keepMs":null}'
curl -H "$H" -o rec.ts $URL/jobs/<id>/file
curl -H "$H" -X DELETE $URL/jobs/<id>
```

## Keep-alive (stops the free instance from sleeping)

Render spins a free service down after 15 minutes without inbound requests. `keepalive.gs` is a Google
Apps Script that calls `GET /ping` every 5 minutes.

1. script.google.com > **New project**. It must be **its own project** (do not add it to another script).
2. Paste `keepalive.gs`, set `SERVER_URL` to the service URL (no trailing slash).
3. Select `installTrigger` > **Run** once and accept the permissions. It removes only existing
   `keepAlive` triggers and creates a time-driven one (every 5 minutes). Check *Triggers* and
   *Executions*; run `keepAlive` once by hand to see `ping -> HTTP 200` in the log.

## API summary

All JSON is UTF-8. Errors are `{"error":"<code>","detail":"<text>"}` (detail optional). Everything except
`GET /ping` needs the bearer header. 10 failed attempts from one IP within a minute: that IP gets
`429` for a minute (the first ten failures answer `401`; the client IP is the first `X-Forwarded-For`
entry when present).

| Call | Result |
|---|---|
| `GET /ping` | `200 ok` (no auth, no work, not logged) |
| `GET /info` | `{"version":1,"jobs","running","maxRunning","freeBytes","awayLimitMs"}` |
| `POST /jobs` `{"url","quality":"SAME\|BEST\|SAVER","height","name","channelId","stopAfterMs"?,"breaks"?:[{"startMs","lengthMs"}]}` | `201` job; `400 bad_request` / `forbidden_address`; `429 busy`; `507 disk_full` |
| `GET /jobs` | `{"jobs":[...]}` newest first (not a heartbeat) |
| `GET /jobs/{id}` | job JSON; **this is the heartbeat**; `404 not_found` |
| `POST /jobs/{id}/stop` `{"keepMs":int\|null}` | stops (SIGINT to ffmpeg, waits up to 30 s), optionally trims to the first `keepMs` ms; returns the job (`done`/`USER`); idempotent; counts as heartbeat |
| `POST /jobs/{id}/pause`, `POST /jobs/{id}/resume` (body `{}`) | while paused nothing is written (the stop time keeps counting); idempotent; returns the job; counts as heartbeat; `404 not_found` |
| `GET`/`HEAD /jobs/{id}/file` | `200`/`206` (single `Range`), `416`, `404`; `video/mp2t`, 64 KB chunks. **Also while the job is still recording**: it serves the bytes written so far (`416` while there are none yet); fetching counts as a heartbeat |
| `DELETE /jobs/{id}` | `204` (stops if running, removes files); `404` if unknown |

Job states: `starting` (until the first bytes), `recording`, `done` (a file with bytes > 0 exists; `reason` says
why it ended: `USER`, `PHONE_AWAY`, `ENDED`, `NO_DATA`, `DISK_FULL`, `TIME_LIMIT`, `TIMER`, `ERROR`, `RESTART`) and
`failed` (nothing was recorded; `reason` `ERROR`/`NO_DATA`, `detail` is a short sentence from ffmpeg's error
output with every URL removed, e.g. "The channel refused the connection (HTTP 403); it may be blocked for the
server's country").

Behaviour worth knowing:

* `POST .../stop` can block for up to 30 s (ffmpeg shutdown) plus the trim time (stream copy, so seconds for
  hundreds of MB, slower on the free 0.1 CPU). Give clients a read timeout of 2 minutes or more for it.
  `keepMs` must be a positive integer or `null`; stopping a job that has no bytes yet gives `failed`/`NO_DATA`.
* Away rule: a job without a stop time ends with `PHONE_AWAY` after `AWAY_LIMIT_SECONDS` without a heartbeat. A job with
  `stopAfterMs` never does: the job JSON then has `awayLimitMs: 0` and `awayLeftMs: null`, and it ends at its stop time
  (`TIMER`) whether the phone is online or not.
* Growing file: while the job records, `rec.ts` only grows, so the phone can keep a copy by asking for the bytes it does
  not have yet (`Range: bytes=<what it has>-`). When the server rewrites the file (a trim after Stop with `keepMs`, or the
  late trim below) the job's `fileRev` goes up by one; a client whose copy has another `fileRev` starts again from 0.
* Late stop: if the phone pressed Stop while offline and only gets through after the server already gave up
  (`done`/`PHONE_AWAY`), a `stop` with `keepMs` shorter than the recording trims the file once to that length and
  the job becomes `USER`. A `stop` without `keepMs` leaves a `PHONE_AWAY` job as it is.
* Timer and breaks: `stopAfterMs` (0 / absent = none, at most 24 h) ends the recording that long after it began (`done`/`TIMER`);
  `breaks` (at most 40, sorted and merged by the server, cut to the stop time) are stretches counted from the same start in which nothing is
  written; a break counts towards the stop time. The clock is the stream's own PCR timestamps in ffmpeg's MPEG-TS output (not wall time, because ffmpeg
  buffers a few seconds first). Decisions are made per chunk of data by its middle, and writing resumes at the next whole 188-byte TS packet, so a break is
  exact to about a second; resuming in the middle of a picture group can give a few glitchy seconds, and the gap in the timestamps stays in the file. The job JSON
  adds `stopAfterMs` (so a client can tell this server knows the timer), `elapsedMs` (timeline), `paused` and `onBreak`; `durationMs` is the kept video only.
  A plan that keeps nothing (everything was a break or a pause) ends as `failed`/`NO_DATA`. A stop time longer than `MAX_JOB_SECONDS` replaces it for
  that job. `keepMs` trimming on stop is applied only when nothing was left out.
* If ffmpeg exits by itself without the stream having ended, it is relaunched after 3 s and appends to the same
  file (a recording with several runs is still one valid MPEG-TS). If it exits three times in a row before any
  byte arrived, the job fails with `ERROR` after about 10 s instead of waiting the full 45 s.
* Quality: only for URLs containing `.m3u8`/`.m3u`, the server fetches the playlist once (2 MB, 10 s). For a master
  playlist it picks the variant (`SAME` nearest to `height`, `BEST` highest bandwidth, `SAVER` tallest <= 480 px
  else the lowest) and gives ffmpeg that variant. If the variant uses a separate audio rendition, ffmpeg gets
  the master URL instead and picks its best streams (the chosen quality is then not honoured). Direct streams are
  never opened by the server first (single-use tokens and connection limits), ffmpeg gets the only connection.
* A recording always keeps ffmpeg's default stream selection (best video + best audio).

## Run and test locally

```sh
ACCESS_CODE=0123456789abcdef0123 PORT=10000 python3 server.py        # needs ffmpeg on PATH
cd server && python3 -m unittest discover -s tests -v                  # needs ffmpeg + ffprobe, ~2 minutes
```

The tests start the real server as a subprocess against a locally generated origin (live HLS master with
two variants, media playlist, live and finite `.ts`) with `ALLOW_PRIVATE_URLS=1` and `AWAY_LIMIT_SECONDS=6`.

## Limits of the free plan (be honest with users)

* **Restarts wipe the files.** The disk is ephemeral: every deploy, restart, crash or spin-down loses
  all recordings and jobs. Download soon after stopping. (Where the disk does survive, e.g. when running
  locally, a job interrupted by a restart is kept as `done`/`RESTART` with whatever was written.)
* **Cold start.** After a spin-down the first request takes about a minute. The keep-alive pinger avoids it
  but is not a guarantee.
* **750 free instance hours per month** is just enough for one always-on service (31 x 24 = 744 h). A second
  free service in the same workspace would exhaust it.
* **5 GB/month outbound bandwidth** on the free workspace (the figure at the time of writing; re-check Render's
  current pricing page): every download counts, and so does a re-download after a broken transfer. One 1 GB recording
  downloaded 5 times uses it all. Recording itself is inbound traffic.
* **512 MB RAM, 0.1 CPU.** Stream copy needs little; two parallel jobs is the configured maximum. If `DATA_DIR`
  were on a RAM-backed filesystem recordings would eat memory (the default `/tmp` is the container disk on Render).
* **Geo-blocking.** The server records from Singapore; channels that only allow other countries fail, usually
  with HTTP 403 in `detail`. Some providers also block data-center addresses.
* Free instances may be restarted by Render at any time.

## Security notes

* `ACCESS_CODE` is the only credential: use 16+ random characters. Compared with `hmac.compare_digest`.
* The stream URL lives only in memory while a job runs. It is never written to `job.json`, never returned by
  the API, never logged (logs hold one `start` and one `end reason=...` line per job, with the job id).
  ffmpeg gets a copy of the environment without `ACCESS_CODE`.
* SSRF: `POST /jobs` accepts only `http`/`https`, resolves the host name and rejects loopback, private,
  link-local (incl. 169.254.169.254), CGNAT (100.64/10), multicast, reserved and unspecified addresses for IPv4
  and IPv6 (also v4-mapped, 6to4, Teredo, NAT64), with `400 forbidden_address`. ffmpeg runs with
  `-protocol_whitelist http,https,tcp,tls,crypto`, so `file:`, `concat:`, `data:` etc. cannot be used. The
  playlist probe re-checks its own redirects and the variant URL it picks.
  **Limits:** the host name is resolved once by the server and again by ffmpeg (DNS rebinding can swap in a
  private address in between), and ffmpeg itself follows HTTP redirects and the URLs inside HLS playlists
  without the server re-checking them. The check blocks the obvious cases; it is not a sandbox. Running the
  service in a container without access to anything sensitive (the Render default) is the real protection.
* `X-Forwarded-For` is trusted for the throttle (as specified). A client can fake it to dodge the per-IP
  throttle; the long random `ACCESS_CODE` is what keeps guessing infeasible.
