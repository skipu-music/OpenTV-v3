// Builds slim JSON files from the public iptv-org API into site/data/.
import { mkdir, writeFile } from 'node:fs/promises';
const API = 'https://iptv-org.github.io/api/';
const get = async n => { const r = await fetch(`${API}${n}.json`); if (!r.ok) throw new Error(`${n}: ${r.status}`); return r.json(); };
const [countries, channels, streams, logos, cats] = await Promise.all([
  ...['countries', 'channels', 'streams'].map(get), get('logos').catch(() => []), get('categories').catch(() => [])]);

const logoOf = {};   // best logo per channel (newer API keeps logos in logos.json)
for (const x of logos) {
  if (!x.channel || !x.url?.startsWith('https://')) continue;
  const score = (x.in_use ? 1e6 : 0) + (x.feed ? 0 : 1e5) + Math.min(x.width || 0, 512);
  if (!logoOf[x.channel] || score > logoOf[x.channel].score) logoOf[x.channel] = { url: x.url, score };
}
const byChannel = {};
for (const s of streams) {   // browser-playable only: HTTPS, no custom headers
  if (!s.channel || !s.url?.startsWith('https://') || s.user_agent || s.referrer || s.http_referrer) continue;
  (byChannel[s.channel] ??= []).push({ u: s.url, q: s.quality || '' });
}
const byCountry = {}, byGenre = {}, searchIdx = [];
for (const c of channels) {
  if (c.is_nsfw || c.closed || !byChannel[c.id]) continue;
  const l = logoOf[c.id]?.url || c.logo || '', k = c.categories || [];
  (byCountry[c.country] ??= []).push({ id: c.id, n: c.name, l, c: k, s: byChannel[c.id] });
  for (const g of k) (byGenre[g] ??= []).push({ cc: c.country, id: c.id, n: c.name, l });
  searchIdx.push([c.name, c.country, c.id]);
}
await mkdir('site/data/g', { recursive: true });
const index = [];
for (const co of countries) {
  const list = byCountry[co.code]; if (!list) continue;
  list.sort((a, b) => a.n.localeCompare(b.n));
  index.push({ code: co.code, name: co.name, count: list.length });
  await writeFile(`site/data/${co.code}.json`, JSON.stringify(list));
}
index.sort((a, b) => a.name.localeCompare(b.name));
const genres = [];
for (const [id, list] of Object.entries(byGenre)) {
  list.sort((a, b) => a.n.localeCompare(b.n));
  genres.push({ id, name: cats.find(c => c.id === id)?.name || id, count: list.length });
  await writeFile(`site/data/g/${id}.json`, JSON.stringify(list));
}
genres.sort((a, b) => a.name.localeCompare(b.name));
await writeFile('site/data/countries.json', JSON.stringify(index));
await writeFile('site/data/categories.json', JSON.stringify(genres));
await writeFile('site/data/search.json', JSON.stringify(searchIdx));
console.log(`${index.length} countries, ${genres.length} genres, ${searchIdx.length} channels`);
