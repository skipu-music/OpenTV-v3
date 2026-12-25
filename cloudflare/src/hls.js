// A small HLS (.m3u8) reader, just enough to record a stream. The rules are the same as the phone's own recorder
// (android/.../record/Hls.kt), so a channel behaves the same on both.

const VIDEO_CODECS = ['avc1', 'avc3', 'hvc1', 'hev1', 'vp09', 'vp9', 'av01', 'mp4v'];

export const isPlaylist = (text) => text.replace(/^[\uFEFF\s]+/, '').startsWith('#EXTM3U');

/** KEY=value,KEY="quoted, value" -> object with upper-case keys. */
export function attributes(text) {
  const out = {};
  let i = 0;
  const n = text.length;
  while (i < n) {
    while (i < n && (text[i] === ',' || text[i] === ' ')) i++;
    const eq = text.indexOf('=', i);
    if (eq < 0) break;
    const name = text.slice(i, eq).trim().toUpperCase();
    i = eq + 1;
    let value;
    if (text[i] === '"') {
      const close = text.indexOf('"', i + 1);
      value = text.slice(i + 1, close < 0 ? n : close);
      i = close < 0 ? n : close + 1;
    } else {
      const comma = text.indexOf(',', i);
      value = text.slice(i, comma < 0 ? n : comma).trim();
      i = comma < 0 ? n : comma;
    }
    if (name) out[name] = value;
  }
  return out;
}

/** [ref] made absolute against [base]; '' when it is not a usable web address. */
export function absolute(base, ref) {
  try {
    const u = new URL(ref.trim(), base);
    return u.protocol === 'http:' || u.protocol === 'https:' ? u.href : '';
  } catch {
    return '';
  }
}

/** Parses a playlist loaded from [base] (the address after redirects); null when it is not one. */
export function parsePlaylist(text, base) {
  if (!isPlaylist(text)) return null;
  const lines = text.split('\n').map((l) => l.replace(/^[\uFEFF\s]+|\s+$/g, '')).filter(Boolean);
  return lines.some((l) => l.startsWith('#EXT-X-STREAM-INF')) ? parseMaster(lines, base) : parseMedia(lines, base);
}

const after = (line) => line.slice(line.indexOf(':') + 1);

function parseMaster(lines, base) {
  // Audio groups that live in their own playlist.
  const separate = new Set(
    lines.filter((l) => l.startsWith('#EXT-X-MEDIA:')).map((l) => attributes(after(l)))
      .filter((a) => (a.TYPE || '').toUpperCase() === 'AUDIO' && a.URI && a['GROUP-ID'] !== undefined)
      .map((a) => a['GROUP-ID']),
  );
  const variants = [];
  for (let i = 0; i < lines.length; i++) {
    if (!lines[i].startsWith('#EXT-X-STREAM-INF:')) continue;
    const a = attributes(after(lines[i]));
    let j = i + 1;
    while (j < lines.length && lines[j].startsWith('#')) j++;
    if (j >= lines.length) break;
    const url = absolute(base, lines[j]);
    i = j;
    if (!url) continue;
    const [w, h] = String(a.RESOLUTION || '').toLowerCase().split('x').map((v) => parseInt(v, 10) || 0);
    const codecs = a.CODECS || '';
    const hasVideo = (h || 0) > 0 || (w || 0) > 0 || VIDEO_CODECS.some((c) => codecs.toLowerCase().includes(c));
    variants.push({
      url,
      bandwidth: parseInt(a.BANDWIDTH || a['AVERAGE-BANDWIDTH'], 10) || 0,
      height: h || 0,
      // Sound only: codecs are listed and none of them is a picture, and no picture size is given.
      audioOnly: codecs !== '' && !hasVideo,
      separateAudio: a.AUDIO !== undefined && separate.has(a.AUDIO),
    });
  }
  return { master: true, variants };
}

function byteRange(text) {
  const [len, off] = text.trim().replace(/^"|"$/g, '').split('@');
  const length = parseInt(len, 10);
  if (!Number.isFinite(length) || length <= 0) return null;
  return { length, offset: off === undefined ? null : parseInt(off, 10) };
}

function parseKey(a, base) {
  const method = (a.METHOD || 'NONE').toUpperCase();
  if (method === 'NONE') return null;
  const uri = a.URI ? absolute(base, a.URI) : '';
  const format = (a.KEYFORMAT || 'identity').toLowerCase();
  if (method === 'AES-128' && uri && format === 'identity') return { uri, iv: a.IV ? hexIv(a.IV) : null };
  return { unsupported: true }; // SAMPLE-AES, DRM schemes ...
}

/** "0x0011..." -> 16 bytes (short values padded on the left); null if it is not hex. */
export function hexIv(text) {
  let hex = text.trim().replace(/^0x/i, '');
  if (!/^[0-9a-fA-F]{1,32}$/.test(hex)) return null;
  hex = hex.padStart(32, '0');
  return Uint8Array.from({ length: 16 }, (_, i) => parseInt(hex.slice(i * 2, i * 2 + 2), 16));
}

/** The default IV of AES-128 HLS: the media sequence number as a 16-byte big-endian number. */
export function ivForSequence(sequence) {
  const iv = new Uint8Array(16);
  let v = BigInt(sequence);
  for (let i = 15; i >= 8; i--) {
    iv[i] = Number(v & 0xffn);
    v >>= 8n;
  }
  return iv;
}

function parseMedia(lines, base) {
  let target = 0;
  let sequence = 0;
  let ended = false;
  let key = null;
  let map = null;
  let duration = null;
  let pending = null; // a byte range waiting for its address
  let nextOffset = 0;
  let lastRangeUrl = null;
  const segments = [];
  for (const line of lines) {
    if (line.startsWith('#EXT-X-TARGETDURATION:')) target = Math.ceil(parseFloat(after(line))) || target;
    else if (line.startsWith('#EXT-X-MEDIA-SEQUENCE:')) sequence = parseInt(after(line), 10) || 0;
    else if (line.startsWith('#EXT-X-ENDLIST')) ended = true;
    else if (line.startsWith('#EXT-X-KEY:')) key = parseKey(attributes(after(line)), base);
    else if (line.startsWith('#EXT-X-MAP:')) {
      const a = attributes(after(line));
      const url = a.URI ? absolute(base, a.URI) : '';
      if (!url) map = null;
      else {
        const r = a.BYTERANGE ? byteRange(a.BYTERANGE) : null;
        map = { url, offset: r ? r.offset ?? 0 : null, length: r ? r.length : null };
      }
    } else if (line.startsWith('#EXTINF:')) duration = parseFloat(after(line)) || 0;
    else if (line.startsWith('#EXT-X-BYTERANGE:')) pending = byteRange(after(line));
    else if (line.startsWith('#')) continue;
    else {
      if (duration !== null) {
        const url = absolute(base, line);
        let offset = null;
        let length = null;
        if (pending) {
          length = pending.length;
          offset = pending.offset ?? (url === lastRangeUrl ? nextOffset : 0);
          nextOffset = offset + length;
          lastRangeUrl = url;
        }
        segments.push({ url, durationMs: Math.max(0, Math.round(duration * 1000)), sequence: sequence + segments.length, key, map, offset, length });
      }
      duration = null;
      pending = null;
    }
  }
  if (target <= 0) target = Math.ceil(Math.max(0, ...segments.map((s) => s.durationMs / 1000)) || 6);
  return { master: false, targetDuration: target, mediaSequence: sequence, segments, ended };
}

/**
 * Which quality to record: SAME = nearest height to what is playing, BEST = the highest, SAVER = the tallest up to
 * 480 (else the smallest). Sound-only entries are never chosen. Returns null when there is no picture at all.
 */
export function pickVariant(variants, quality, height) {
  const cands = variants.filter((v) => !v.audioOnly);
  if (cands.length === 0) return null;
  const best = () => cands.reduce((a, b) => (b.bandwidth - a.bandwidth || b.height - a.height) > 0 ? b : a);
  if (quality === 'BEST') return best();
  if (quality === 'SAVER') {
    const small = cands.filter((v) => v.height > 0 && v.height <= 480);
    if (small.length) return small.reduce((a, b) => (b.height - a.height || b.bandwidth - a.bandwidth) > 0 ? b : a);
    const known = cands.filter((v) => v.height > 0);
    return (known.length ? known : cands).reduce((a, b) => (b.height - a.height || b.bandwidth - a.bandwidth) < 0 ? b : a);
  }
  const known = cands.filter((v) => v.height > 0);
  if (!height || height <= 0 || known.length === 0) return best();
  return known.reduce((a, b) => (Math.abs(b.height - height) - Math.abs(a.height - height) || b.bandwidth - a.bandwidth) < 0 ? b : a);
}

/** Where to begin in a live playlist: about three pieces behind the newest one, as players do. */
export function startSequence(media) {
  const n = media.segments.length;
  return media.mediaSequence + Math.max(0, n - 3);
}

/** What kind of file the recording is, from the first bytes of the video. */
export function sniff(head, urlHint = '') {
  const at = (i) => (i < head.length ? head[i] : -1);
  const text = (o, s) => [...s].every((c, i) => at(o + i) === c.charCodeAt(0));
  const path = urlHint.split(/[?#]/)[0].toLowerCase();
  if (at(0) === 0x47) return 'ts';
  if (['ftyp', 'styp', 'moof', 'moov', 'sidx'].some((s) => text(4, s))) return 'mp4';
  if (text(0, 'ID3')) return path.endsWith('.mp3') ? 'mp3' : 'aac';
  if (at(0) === 0xff && (at(1) & 0xf6) === 0xf0) return 'aac';
  if (at(0) === 0xff && (at(1) & 0xe0) === 0xe0) return 'mp3';
  if (/\.(mp4|m4s|m4v|cmfv)$/.test(path)) return 'mp4';
  if (path.endsWith('.aac')) return 'aac';
  if (path.endsWith('.mp3')) return 'mp3';
  return 'ts';
}
