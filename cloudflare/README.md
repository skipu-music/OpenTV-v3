# OpenTV recorder on Cloudflare Workers

The same recording server as `server/` (the Render one), built on a free Cloudflare account: no card, no sleeping,
and recordings stay until they are deleted or three days have passed. The app talks to both in the same way
(see `server/README.md` for the requests), so only the server address changes.

## Put it online

Needs Node 22.19 or newer and a free Cloudflare account.

```sh
cd cloudflare
npm ci
npx wrangler login                  # or set CLOUDFLARE_API_TOKEN (template "Edit Cloudflare Workers")
npx wrangler deploy                 # prints https://opentv-recorder.<account>.workers.dev
npx wrangler secret put ACCESS_CODE # at least 16 characters; type it when asked, never write it in a file
```

`https://opentv-recorder.<account>.workers.dev/ping` should answer `ok`. That address goes into the repository's
`recorder-url.txt`. If the access code stays the same as before, the app does not ask for it again.

Check the server once it is online (records one minute of a public test stream, downloads it, deletes it):

```sh
RECORDER_CODE=<the access code> node smoke.mjs https://opentv-recorder.<account>.workers.dev
```

No keep-alive pings are needed.

## How it works

- `src/index.js` checks the access code and sends files.
- `src/hub.js` is one Durable Object that keeps the list of recordings. An alarm wakes it every few seconds; it reads
  the channel's HLS playlist and notes what is new.
- `src/shard.js` stores the video: each Shard object downloads pieces, keeps up to 800 MB, and streams them back.
- `src/hls.js` and `src/rules.js` follow the phone recorder and the Python server.

## Daily schedules (this server only)

The server can start and end a recording by itself at the same time every day, with the phone off. The Render server in
`server/` does not have this; the app then says that the server has to be updated.

| Request | What it does |
|---|---|
| `GET /schedules` | the list (channel addresses are never sent back) |
| `POST /schedules` | make one: `owner`, `url`, `altUrls` (up to 3), `name`, `channelId`, `quality`, `height`, `startMinute`, `endMinute` (minutes of the day), `tz` (such as `Asia/Dhaka`), `days` (0 = every day) |
| `POST /schedules/{id}/on`, `/off` | turn it on or off (a recording already running is not stopped) |
| `POST /schedules/{id}/take` | `owner`: another install of the app brings its recordings home from now on |
| `DELETE /schedules/{id}` | remove it |

Its recordings are ordinary jobs with `scheduleId` and `owner`. They end one minute after the schedule's end time
(`SCHEDULE_END_PAD_SECONDS`, because live streams run behind the clock), not when the phone is away. A channel that gives nothing is tried again (`SCHEDULE_TRIES` 3, every `SCHEDULE_RETRY_SECONDS` 120) with its
next address. One recording is 6 hours at most, there are 10 schedules at most, and the limit of 2 running jobs
includes scheduled ones.

## Free plan limits that matter

| What | Limit | What it means here |
|---|---|---|
| Storage | 5 GB in the account | The server stops at 4.7 GB (`QUOTA_BYTES`). Delete old recordings in the app: Recordings → Server storage |
| Rows written | 100,000 a day | Several hours of recording a day fit easily; recording around the clock would not |
| Requests | 100,000 a day | Plenty for one household |

Limits change; check <https://developers.cloudflare.com/durable-objects/platform/pricing/>.

## What it cannot record

Only HLS (`.m3u8`) channels, which is almost all of them. Not: channels that send their sound as a separate stream,
DRM-protected channels, DASH, and endless single-file streams. The app says so; those can be recorded on the phone.

## Settings (optional, `vars` in `wrangler.jsonc`)

`MAX_RUNNING` 2, `MAX_JOBS` 30, `RETENTION_HOURS` 72, `AWAY_LIMIT_SECONDS` 1800, `MAX_JOB_SECONDS` 21600,
`NO_DATA_SECONDS` 90, `START_TIMEOUT_SECONDS` 45, `QUOTA_BYTES`, `MIN_FREE_BYTES`, `SHARD_LIMIT_BYTES`,
`DOWNLOAD_CAP_BYTES`, `SCHEDULE_TRIES` 3, `SCHEDULE_RETRY_SECONDS` 120,
`SCHEDULE_END_PAD_SECONDS` 60.

## Tests

`npm test` runs the whole server on this computer against a pretend channel.

## Installed by the app ("Connect Cloudflare")

The Android app can install this server into a viewer's own Cloudflare account, under the name `opentv-app` (so that a
server deployed by hand as `opentv-recorder` in the same account is left alone). The build copies `src/*.js` and
`wrangler.jsonc` into the APK; the app uploads them through Cloudflare's API with a plain-text `ACCESS_CODE` that it
makes itself, and an `APP_BUILD` number so that an older app never replaces newer files. A change to the server
therefore reaches those accounts with the next app update; `test/appinstall.test.mjs` says what the app can carry out.
