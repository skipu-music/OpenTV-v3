'use strict';
const $ = s => document.querySelector(s);
const esc = s => String(s ?? '').replace(/[&<>"]/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[m]));
const S = {
  get(k, d) { try { return JSON.parse(localStorage.getItem(k)) ?? d } catch { return d } },
  set(k, v) { try { localStorage.setItem(k, JSON.stringify(v)) } catch {} }
};
const ic = n => `<svg class="i"><use href="#i-${n}"/></svg>`;
const body = document.body, v = $('#video'), stage = $('#stage'), player = $('#player'), panel = $('#panel'), side = $('#side');
let countries = [], genres = [], cache = {}, search = null, cur = null, nav = [], hls = null, src = 0, wake = null;
let favs = S.get('favs', []), recent = S.get('recent', []), vol = S.get('vol', 1);
let pref = { q: 'auto', ds: false, fit: 'contain', ...S.get('pref', {}) };
let aSel = 'auto', sleepM = 0, sleepT, ut, ht, g = null, lastTap = 0, pageList = [], pageCat = '';
document.querySelectorAll('[data-ic]').forEach(e => e.innerHTML = ic(e.dataset.ic));

const json = async p => { const r = await fetch(p); if (!r.ok) throw Error(p); return r.json() };
const country = async cc => cache[cc] ??= (await json(`data/${cc}.json`)).map(c => ({ ...c, cc }));
const ref = c => ({ cc: c.cc, id: c.id, n: c.n, l: c.l || '' });
const isFav = r => favs.some(f => f.id === r.id);
const href = r => `#/w/${r.cc}/${encodeURIComponent(r.id)}`;
const catName = id => genres.find(x => x.id === id)?.name || id;
const msg = t => $('#msg').textContent = t;
const savePref = () => S.set('pref', pref);
const flag = cc => `<img class="fl" src="https://flagcdn.com/w80/${(cc === 'UK' ? 'gb' : cc).toLowerCase()}.png" alt="" loading="lazy" onerror="this.remove()">`;
const logo = r => !pref.ds && r.l
  ? `<img loading="lazy" src="${esc(r.l)}" alt="" data-n="${esc(r.n[0])}" onerror="this.outerHTML='<i>'+this.dataset.n+'</i>'">`
  : `<i>${esc(r.n[0])}</i>`;
const row = r => `<div class="row${cur?.id === r.id ? ' on' : ''}"><a href="${href(r)}">${logo(r)}<span>${esc(r.n)}</span></a><button class="star${isFav(r) ? ' on' : ''}" data-fav="${r.cc}|${esc(r.id)}" aria-label="Favorite">${ic('star')}</button></div>`;
const card = (spec, icon, label, sub) => `<div class="row"><button class="go" data-nav="${esc(spec)}"><span class="ico">${icon}</span><span>${esc(label)}</span>${sub != null ? `<em>${sub}</em>` : ''}</button></div>`;

/* ---------- theme ---------- */
const root = document.documentElement;
root.dataset.theme = S.get('theme', matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark');
$('#theme').onclick = () => { root.dataset.theme = root.dataset.theme === 'dark' ? 'light' : 'dark'; S.set('theme', root.dataset.theme) };

/* ---------- pages ---------- */
async function home(q = '') {
  let h = '';
  if (q.length > 1) {
    search ??= await json('data/search.json');
    const m = search.filter(x => x[0].toLowerCase().includes(q)).slice(0, 60).map(x => ({ n: x[0], cc: x[1], id: x[2], l: '' }));
    if (m.length) h += `<h2>Channels</h2><div class="grid">${m.map(row).join('')}</div>`;
  }
  const cs = countries.filter(c => c.name.toLowerCase().includes(q));
  if (!q && recent.length) h += `<h2>Continue watching</h2><div class="grid">${recent.map(row).join('')}</div>`;
  if (!q && genres.length) h += `<h2>Genres</h2><div class="chips">${genres.map(x => `<a class="chip" href="#/g/${esc(x.id)}">${esc(x.name)}</a>`).join('')}</div>`;
  h += `<h2>Countries</h2><div class="grid">${cs.map(c => `<a class="co" href="#/c/${c.code}">${flag(c.code)}${esc(c.name)}<em>${c.count}</em></a>`).join('')}</div>`;
  $('#view').innerHTML = h;
}
function drawGrid() {
  const q = $('#q').value.trim().toLowerCase();
  $('#grid').innerHTML = pageList.filter(c => (!pageCat || c.c?.includes(pageCat)) && c.n.toLowerCase().includes(q)).map(row).join('') || '<p class="empty">No channels.</p>';
  document.querySelectorAll('[data-cat]').forEach(b => b.classList.toggle('on', b.dataset.cat === pageCat));
}
async function page(k, a) {
  const V = $('#view'); pageCat = '';
  if (k === 'c') {
    const co = countries.find(c => c.code === a);
    if (!co) { V.innerHTML = '<p class="empty">Country not found.</p>'; return }
    pageList = await country(a);
    const cats = [...new Set(pageList.flatMap(c => c.c || []))].sort();
    V.innerHTML = `<h1>${flag(a)} ${esc(co.name)}</h1>${cats.length ? `<div class="chips"><button class="chip on" data-cat="">All</button>${cats.map(x => `<button class="chip" data-cat="${esc(x)}">${esc(catName(x))}</button>`).join('')}</div>` : ''}<div class="grid" id="grid"></div>`;
    drawGrid();
  } else if (k === 'g') {
    pageList = await json(`data/g/${a}.json`).catch(() => []);
    V.innerHTML = `<h1>${esc(catName(a))}</h1><div class="grid" id="grid"></div>`; drawGrid();
  } else if (k === 'fav') {
    V.innerHTML = '<h1>Favorites</h1>' + (favs.length ? `<div class="grid">${favs.map(row).join('')}</div>` : '<p class="empty">Tap the star next to a channel to save it here.</p>');
  } else home();
}
async function route() {
  const [, k, a, b] = location.hash.split('/');
  $('#q').value = ''; panel.hidden = true;
  body.classList.toggle('watch', k === 'w');
  body.classList.toggle('mini', k !== 'w' && !!cur);
  if (k !== 'w') return page(k, a);
  const id = decodeURIComponent(b || '');
  let ch; try { ch = (await country(a)).find(c => c.id === id) } catch {}
  if (!ch) { body.classList.remove('watch'); $('#view').innerHTML = '<p class="empty">Channel not found. <a href="#/"><u>Back home</u></a></p>'; return }
  const t = nav.at(-1);
  if (!t || (t.k === 'ch' && !itemsOf(t).some(r => r.id === id))) resetNav(a);
  if (cur?.id !== id) tune(ch);
  renderSide();
}

/* ---------- channel browser (side list / bottom strip) ---------- */
const itemsOf = t => t.src === 'recent' ? recent : t.src === 'fav' ? favs : t.items;
const pl = () => { const t = nav.at(-1); return t?.k === 'ch' ? itemsOf(t) : (cache[cur?.cc] || []) };
function resetNav(cc) {
  nav = [{ k: 'menu', t: 'Live TV' }, { k: 'ch', t: countries.find(c => c.code === cc)?.name || cc, items: cache[cc], src: 'country:' + cc }];
}
function renderSide() {
  const t = nav.at(-1), f = $('#sq').value.trim().toLowerCase(), by = x => !f || (x.n || x.name).toLowerCase().includes(f);
  $('#bt').textContent = t.t; $('#back').hidden = nav.length < 2; $('#sq').hidden = t.k === 'menu';
  let h = '';
  if (t.k === 'menu') {
    const co = countries.find(c => c.code === cur?.cc);
    if (co) h += card('country:' + co.code, flag(co.code), co.name, co.count);
    h += card('recent', ic('clock'), 'Recent', recent.length) + card('fav', ic('star'), 'Favorites', favs.length)
      + card('countries', ic('globe'), 'Countries', countries.length) + card('genres', ic('tag'), 'Genres', genres.length);
  } else if (t.k === 'countries') h = countries.filter(by).map(c => card('country:' + c.code, flag(c.code), c.name, c.count)).join('');
  else if (t.k === 'genres') h = genres.filter(by).map(x => card('genre:' + x.id, ic('tag'), x.name, x.count)).join('');
  else h = itemsOf(t).filter(by).map(row).join('');
  $('#list').innerHTML = h || '<p class="empty">Nothing here yet.</p>';
  $('#list .on')?.scrollIntoView({ block: 'nearest', inline: 'center' });
}
async function go(spec) {
  const [k, x] = spec.split(':');
  if (k === 'menu' || k === 'countries' || k === 'genres') nav.push({ k, t: { menu: 'Live TV', countries: 'Countries', genres: 'Genres' }[k] });
  else if (k === 'country') nav.push({ k: 'ch', t: countries.find(c => c.code === x)?.name || x, items: await country(x), src: spec });
  else if (k === 'genre') nav.push({ k: 'ch', t: catName(x), items: await json(`data/g/${x}.json`).catch(() => []), src: spec });
  else nav.push({ k: 'ch', t: k === 'recent' ? 'Recent' : 'Favorites', src: k });
  $('#sq').value = ''; renderSide();
}
const step = d => {
  const l = pl(); if (!l.length) return;
  location.hash = href(l[(l.findIndex(r => r.id === cur?.id) + d + l.length) % l.length]);
};

/* ---------- playback ---------- */
function tune(ch) {
  cur = ch; src = 0; aSel = 'auto'; panel.hidden = true; $('#qb').textContent = '';
  recent = [ref(ch), ...recent.filter(r => r.id !== ch.id)].slice(0, 12); S.set('recent', recent);
  $('#title').textContent = ch.n; document.title = `${ch.n} — OpenTV`; $('#fav').classList.toggle('on', isFav(ch));
  if ('mediaSession' in navigator) navigator.mediaSession.metadata = new MediaMetadata({ title: ch.n, artist: 'OpenTV', artwork: ch.l ? [{ src: ch.l }] : [] });
  play(); ui(true);
}
function play() {
  hls?.destroy(); hls = null; msg('Loading…');
  const u = cur.s[src].u;
  if (window.Hls && Hls.isSupported()) {
    hls = new Hls(pref.ds ? { maxBufferLength: 8, maxMaxBufferLength: 12, backBufferLength: 0 } : { lowLatencyMode: true, backBufferLength: 30 });
    hls.loadSource(u); hls.attachMedia(v);
    hls.on(Hls.Events.MANIFEST_PARSED, applyQuality);
    hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, applyAudio);
    hls.on(Hls.Events.LEVEL_SWITCHED, (_, d) => { const l = hls.levels[d.level]; $('#qb').textContent = l?.height ? l.height + 'p' : '' });
    hls.on(Hls.Events.ERROR, (_, d) => {
      if (!d.fatal) return;
      if (d.type === Hls.ErrorTypes.NETWORK_ERROR && !hls._retried) { hls._retried = 1; hls.startLoad() } else fallback();
    });
  } else v.src = u;           // native HLS (Safari / iOS)
  v.play().catch(() => {});
}
function fallback() {
  if (src + 1 < cur.s.length) { src++; play() }
  else msg('This stream is offline or blocked. Try another channel.');
}
function applyQuality() {                       // quality preference + data saver cap
  if (!hls) return;
  const L = hls.levels, better = (i, j) => j < 0 || L[i].height > L[j].height || (L[i].height === L[j].height && L[i].bitrate > L[j].bitrate);
  let best = -1;
  if (pref.q !== 'auto') { L.forEach((l, i) => { if (l.height <= +pref.q && better(i, best)) best = i }); if (best < 0) best = 0 }
  hls.currentLevel = best;
  let cap = -1;
  if (pref.ds) { L.forEach((l, i) => { if (l.height && l.height <= 480 && better(i, cap)) cap = i }); if (cap < 0 && L.length) cap = L.reduce((m, l, i) => l.bitrate < L[m].bitrate ? i : m, 0) }
  hls.autoLevelCapping = cap;
}
function applyAudio() {                         // Auto = stream's default track
  const A = hls?.audioTracks || []; if (A.length < 2) return;
  const i = aSel === 'auto' ? Math.max(0, A.findIndex(t => t.default)) : +aSel;
  if (hls.audioTrack !== i) hls.audioTrack = i;
}
v.addEventListener('error', () => cur && fallback());
v.addEventListener('waiting', () => msg('Buffering…'));
v.addEventListener('playing', () => {
  msg(''); $('#pp').innerHTML = ic('pause');
  navigator.wakeLock?.request('screen').then(l => wake = l).catch(() => {});
});
v.addEventListener('pause', () => { $('#pp').innerHTML = ic('play'); wake?.release(); wake = null; ui(true) });
document.addEventListener('visibilitychange', () => { if (!document.hidden && !v.paused) navigator.wakeLock?.request('screen').then(l => wake = l).catch(() => {}) });
if ('mediaSession' in navigator) {
  const m = navigator.mediaSession;
  m.setActionHandler('previoustrack', () => step(-1)); m.setActionHandler('nexttrack', () => step(1));
  m.setActionHandler('play', () => v.play()); m.setActionHandler('pause', () => v.pause());
}

/* ---------- settings panel ---------- */
function renderPanel() {
  const L = hls?.levels || [], hs = [...new Set(L.map(l => l.height).filter(Boolean))].sort((a, b) => b - a);
  const opt = (k, val, label, on) => `<button class="opt${on ? ' on' : ''}" data-set="${k}:${val}"><span>${label}</span>${on ? ic('check') : ''}</button>`;
  const sw = (k, label, on) => `<button class="opt${on ? ' on' : ''}" data-set="${k}:t"><span>${label}</span><span class="sw"></span></button>`;
  let h = '<h4>Quality</h4>' + (L.length ? opt('q', 'auto', 'Auto', pref.q === 'auto') + hs.map(x => opt('q', x, x + 'p', pref.q == x)).join('') : '<p class="note">Selected automatically by your device.</p>');
  const A = hls?.audioTracks || [], T = hls?.subtitleTracks || [];
  if (A.length > 1) h += '<h4>Audio</h4>' + opt('a', 'auto', 'Auto', aSel === 'auto') + A.map((t, i) => opt('a', i, esc(t.name || t.lang || 'Track ' + (i + 1)), aSel === i)).join('');
  if (T.length) h += '<h4>Captions</h4>' + opt('c', -1, 'Off', hls.subtitleTrack < 0) + T.map((t, i) => opt('c', i, esc(t.name || t.lang || 'Track ' + (i + 1)), hls.subtitleTrack === i)).join('');
  h += '<h4>Playback</h4>' + sw('ds', 'Data saver (max 480p, small buffer, no logos)', pref.ds) + sw('fit', 'Fill screen (crop edges)', pref.fit === 'cover');
  h += '<h4>Sleep timer</h4>' + [[0, 'Off'], [15, '15 min'], [30, '30 min'], [60, '60 min']].map(([m, l]) => opt('sl', m, l, sleepM === m)).join('');
  panel.innerHTML = h;
}
panel.addEventListener('click', e => {
  const b = e.target.closest('[data-set]'); if (!b) return;
  const [k, x] = b.dataset.set.split(':');
  if (k === 'q') { pref.q = x; savePref(); applyQuality() }
  else if (k === 'a') { aSel = x === 'auto' ? 'auto' : +x; applyAudio() }
  else if (k === 'c' && hls) hls.subtitleTrack = +x;
  else if (k === 'fit') { pref.fit = pref.fit === 'cover' ? 'contain' : 'cover'; savePref(); v.style.objectFit = pref.fit }
  else if (k === 'sl') { sleepM = +x; clearTimeout(sleepT); if (sleepM) sleepT = setTimeout(() => { v.pause(); toast('Sleep timer ended') }, sleepM * 6e4) }
  else if (k === 'ds') { pref.ds = !pref.ds; savePref(); if (cur) play(); route() }
  renderPanel();
});
v.style.objectFit = pref.fit;

/* ---------- volume & controls ---------- */
function toast(t) { const h = $('#hud'); h.textContent = t; h.classList.add('on'); clearTimeout(ht); ht = setTimeout(() => h.classList.remove('on'), 900) }
function setVol(x, quiet) {
  vol = Math.min(1, Math.max(0, x)); v.volume = vol; v.muted = vol === 0; S.set('vol', vol);
  $('#vl').value = vol; $('#mute').innerHTML = ic(v.muted ? 'mute' : 'vol'); if (!quiet) toast(`Volume ${Math.round(vol * 100)}%`);
}
setVol(vol, true);
const pp = () => v.paused ? v.play() : v.pause();
function ui(show) {
  player.classList.toggle('show', show ?? !player.classList.contains('show'));
  clearTimeout(ut);
  if (player.classList.contains('show') && !v.paused) ut = setTimeout(() => player.classList.remove('show'), 3500);
}
async function toggleFS() {
  const fs = stage.classList.contains('fs');
  stage.classList.toggle('fs', !fs); side.classList.remove('open'); $('#fs').innerHTML = ic(fs ? 'fs' : 'fsx');
  try {
    if (fs) { if (document.fullscreenElement) await document.exitFullscreen(); screen.orientation?.unlock?.() }
    else { await stage.requestFullscreen?.(); await screen.orientation?.lock?.('landscape') }
  } catch {}
}
document.addEventListener('fullscreenchange', () => { if (!document.fullscreenElement && stage.classList.contains('fs')) toggleFS() });
const toggleList = () => stage.classList.contains('fs') ? side.classList.toggle('open') : side.scrollIntoView({ behavior: 'smooth' });
$('#pp').onclick = pp; $('#prev').onclick = () => step(-1); $('#nxt').onclick = () => step(1);
$('#mute').onclick = () => { v.muted = !v.muted; $('#mute').innerHTML = ic(v.muted ? 'mute' : 'vol') };
$('#vl').oninput = e => setVol(+e.target.value);
$('#fs').onclick = toggleFS; $('#lst').onclick = toggleList; $('#bx').onclick = () => side.classList.remove('open');
$('#pip').onclick = () => (document.pictureInPictureElement ? document.exitPictureInPicture() : v.requestPictureInPicture?.())?.catch?.(() => {});
$('#set').onclick = () => { panel.hidden = !panel.hidden; if (!panel.hidden) renderPanel() };
$('#fav').onclick = () => cur && toggleFav(cur.cc, cur.id);
$('#min').onclick = () => stage.classList.contains('fs') ? toggleFS() : (location.hash = `#/c/${cur.cc}`);
$('#cl').onclick = e => { e.stopPropagation(); v.pause(); hls?.destroy(); hls = null; v.removeAttribute('src'); cur = null; body.classList.remove('mini') };
$('#back').onclick = () => { nav.pop(); renderSide() };
player.addEventListener('click', e => {
  if (e.target.closest('button,input,#panel')) return;
  if (body.classList.contains('mini')) location.hash = href(cur);
  else if (!panel.hidden) panel.hidden = true;
  else if (!matchMedia('(pointer:coarse)').matches) pp();
});
player.addEventListener('dblclick', e => { if (!e.target.closest('button,input,#panel') && !matchMedia('(pointer:coarse)').matches) toggleFS() });
player.addEventListener('mousemove', () => ui(true));
player.addEventListener('wheel', e => { e.preventDefault(); setVol(vol + (e.deltaY < 0 ? .05 : -.05)) }, { passive: false });

/* touch: swipe left/right = next/previous channel, tap = controls, double-tap = fullscreen */
player.addEventListener('touchstart', e => {
  if (body.classList.contains('mini') || e.target.closest('button,input,#panel')) return;
  const t = e.touches[0]; g = { x: t.clientX, y: t.clientY, t: Date.now() };
}, { passive: true });
player.addEventListener('touchend', e => {
  if (!g) return;
  const t = e.changedTouches[0], dx = t.clientX - g.x, dy = t.clientY - g.y;
  if (Math.abs(dx) > 70 && Math.abs(dx) > Math.abs(dy) * 1.5) step(dx < 0 ? 1 : -1);
  else if (Math.abs(dx) < 12 && Math.abs(dy) < 12 && Date.now() - g.t < 300) {
    const n = Date.now();
    if (!panel.hidden) panel.hidden = true;
    else if (n - lastTap < 300) { lastTap = 0; toggleFS(); ui(true) } else { lastTap = n; ui() }
  }
  g = null; e.preventDefault();
}, { passive: false });
player.addEventListener('touchcancel', () => g = null);

addEventListener('keydown', e => {
  if (/INPUT|TEXTAREA/.test(e.target.tagName) || e.ctrlKey || e.metaKey) return;
  const k = e.key.toLowerCase();
  if (k === 'escape') { panel.hidden = true; side.classList.remove('open'); return }
  if (!cur) return;
  const map = { ' ': pp, k: pp, m: () => $('#mute').click(), f: toggleFS, n: () => step(1), p: () => step(-1), pagedown: () => step(1), pageup: () => step(-1), arrowup: () => setVol(vol + .05), arrowdown: () => setVol(vol - .05), c: toggleList, s: () => $('#set').click() };
  if (map[k]) { e.preventDefault(); map[k]() }
});

/* ---------- search, filters, favorites ---------- */
$('#q').addEventListener('input', e => {
  const q = e.target.value.trim().toLowerCase(), k = location.hash.split('/')[1];
  if (k === 'c' || k === 'g') drawGrid(); else if (!k) home(q);
});
$('#sq').addEventListener('input', renderSide);
function toggleFav(cc, id) {
  const had = favs.find(x => x.id === id);
  if (had) favs = favs.filter(x => x !== had);
  else favs.unshift(ref(cache[cc]?.find(c => c.id === id) || recent.find(x => x.id === id) || { cc, id, n: id }));
  S.set('favs', favs);
  document.querySelectorAll(`[data-fav="${cc}|${id}"]`).forEach(b => b.classList.toggle('on', !had));
  if (cur?.id === id) $('#fav').classList.toggle('on', !had);
  if (nav.at(-1)?.src === 'fav' && body.classList.contains('watch')) renderSide();
  if (location.hash.startsWith('#/fav')) route();
}
document.addEventListener('click', e => {
  const f = e.target.closest('[data-fav]'); if (f) { const [cc, id] = f.dataset.fav.split('|'); return toggleFav(cc, id) }
  const n = e.target.closest('[data-nav]'); if (n) return go(n.dataset.nav);
  const c = e.target.closest('[data-cat]'); if (c) { pageCat = c.dataset.cat; drawGrid() }
});
addEventListener('hashchange', () => { if (countries.length) route() });

/* ---------- boot ---------- */
(async () => {
  try { [countries, genres] = await Promise.all([json('data/countries.json'), json('data/categories.json').catch(() => [])]) }
  catch { $('#view').innerHTML = '<p class="empty">Channel data not found. Run <code>node scripts/build-data.mjs</code> first.</p>'; return }
  route();
})();
