// Tests every stream the app offers and writes the list of channels that do not work.
// Run by .github/workflows/check-streams.yml every few hours (after `node scripts/build-data.mjs`):
//   node scripts/check-streams.mjs --data site/data --out status/stream-status.txt
import { mkdir, writeFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { formatStatus, loadOffered, probeAll } from './stream-probe.mjs';

const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
};
const dataDir = arg('data', 'site/data');
const outFile = arg('out', 'status/stream-status.txt');
const concurrency = Number(arg('concurrency', '48'));
const budgetMin = Number(arg('budget-min', '40'));
const limit = Number(arg('limit', '0')); // for trying it out: only the first N channels

let channels = await loadOffered(dataDir);
if (limit > 0) channels = channels.slice(0, limit);
console.log(`${channels.length} channels to test (concurrency ${concurrency}, at most ${budgetMin} min)`);
if (channels.length === 0) {
  console.error('No channel data found: run node scripts/build-data.mjs first.');
  process.exit(1);
}

const started = Date.now();
const results = await probeAll(channels, {
  concurrency,
  deadlineMs: started + budgetMin * 60_000,
  onProgress: (done, total) => console.log(`  ${done}/${total} (${Math.round((Date.now() - started) / 1000)} s)`),
});

const counts = { alive: 0, restricted: 0, dead: 0, unchecked: 0 };
const deadIds = [];
for (const [id, v] of results) {
  counts[v.status]++;
  if (v.status === 'dead') deadIds.push(id);
}
const checked = channels.length - counts.unchecked;
console.log(`working ${counts.alive}, restricted (kept) ${counts.restricted}, dead ${counts.dead}, not reached ${counts.unchecked}`);

// A list that would hide nearly everything means the check itself failed (no network on the runner ...): do not publish it.
if (checked >= 50 && counts.dead > checked * 0.9) {
  console.error(`Refusing to publish: ${counts.dead} of ${checked} look dead, so the check itself probably failed.`);
  process.exit(2);
}

await mkdir(dirname(outFile), { recursive: true });
await writeFile(outFile, formatStatus({ generated: new Date().toISOString(), checked, deadIds }));
console.log(`wrote ${outFile}`);
