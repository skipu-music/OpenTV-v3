// A check of the server once it is online: records one minute of a public test stream, downloads it, deletes it.
//   RECORDER_CODE=<the access code> node smoke.mjs https://opentv-recorder.<account>.workers.dev [stream.m3u8]

const base = (process.argv[2] || '').replace(/\/+$/, '');
const stream = process.argv[3] || 'https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8';
const code = process.env.RECORDER_CODE;
if (!base || !code) {
  console.error('usage: RECORDER_CODE=<access code> node smoke.mjs <server address> [stream address]');
  process.exit(2);
}

const fail = (what) => {
  console.error(`FAILED: ${what}`);
  process.exit(1);
};
const call = (method, path, body, headers = {}) =>
  fetch(base + path, {
    method,
    headers: { Authorization: `Bearer ${code}`, ...headers },
    body: body ? JSON.stringify(body) : undefined,
  });
const json = async (res, what) => {
  const text = await res.text();
  if (!res.ok) fail(`${what}: HTTP ${res.status} ${text.slice(0, 300)}`);
  return JSON.parse(text);
};

if (!(await fetch(`${base}/ping`)).ok) fail('/ping does not answer');
if ((await fetch(`${base}/info`)).status !== 401) fail('/info must refuse a caller without the code');
const before = await json(await call('GET', '/info'), 'info');
console.log(`ok   server answers: ${(before.usedBytes / 1e9).toFixed(2)} of ${(before.totalBytes / 1e9).toFixed(2)} GB used`);

const job = await json(await call('POST', '/jobs', { url: stream, quality: 'SAVER', name: 'Smoke test', channelId: 'smoke', stopAfterMs: 60_000 }), 'create');
let now = job;
for (let i = 0; i < 90 && (now.state === 'starting' || now.state === 'recording'); i++) {
  await new Promise((r) => setTimeout(r, 2000));
  now = await json(await call('GET', `/jobs/${job.id}`), 'status');
  console.log(`     ${now.state}: ${Math.round(now.durationMs / 1000)} s, ${(now.bytes / 1e6).toFixed(1)} MB`);
}
if (now.state !== 'done' || now.bytes <= 0) fail(`the recording ended as ${now.state} / ${now.reason}: ${now.detail}`);
console.log(`ok   recorded (${now.reason}, .${now.extension})`);

let got = 0;
while (got < now.bytes) {
  const res = await call('GET', `/jobs/${job.id}/file`, undefined, got ? { Range: `bytes=${got}-` } : {});
  if (!res.ok) fail(`download: HTTP ${res.status}`);
  const part = (await res.arrayBuffer()).byteLength;
  if (!part) break;
  got += part;
}
if (got !== now.bytes) fail(`downloaded ${got} of ${now.bytes} bytes`);
console.log('ok   downloaded every byte');

const removed = await call('DELETE', `/jobs/${job.id}`);
if (removed.status !== 204) fail(`delete: HTTP ${removed.status}`);
const after = await json(await call('GET', '/info'), 'info');
if (after.usedBytes !== before.usedBytes) fail(`storage was not freed (${before.usedBytes} -> ${after.usedBytes})`);
console.log('ok   deleted, storage free again');
console.log('ALL GOOD');
