// One "shelf" of video data. A free-plan Durable Object holds at most 1 GB, so a recording is spread over several
// of these. It downloads one piece of the stream itself (the bytes never pass through the other objects), stores it
// in rows of 1 MiB, and streams it back when the phone asks.

import { DurableObject } from 'cloudflare:workers';

const ROW = 1024 * 1024;
const MAX_PIECE = 48 * ROW; // a single HLS segment larger than this is not a segment
export const USER_AGENT = 'Mozilla/5.0 (Linux; Android 14) OpenTV';

export class Shard extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
  }

  ensure() {
    this.sql.exec('CREATE TABLE IF NOT EXISTS piece (off INTEGER PRIMARY KEY, data BLOB NOT NULL)');
  }

  /**
   * Downloads [url] (or a byte range of it), decrypts it when [key] is given, and stores it at offset [at] of this
   * shelf. Anything stored at or after [at] by an earlier, failed attempt is replaced.
   */
  async append({ url, offset, length, key, iv, at }) {
    let data;
    try {
      const headers = { 'User-Agent': USER_AGENT };
      if (length != null) headers.Range = `bytes=${offset}-${offset + length - 1}`;
      const res = await fetch(url, { headers, redirect: 'follow', signal: AbortSignal.timeout(20_000) });
      if (!res.ok) {
        await res.body?.cancel();
        return { ok: false, status: res.status };
      }
      if (Number(res.headers.get('content-length') || 0) > MAX_PIECE) {
        await res.body?.cancel();
        return { ok: false, status: 413 };
      }
      data = await readLimited(res, MAX_PIECE);
      if (data === null) return { ok: false, status: 413 };
      // A server that ignores Range sends the whole file: cut out the part that was asked for.
      if (length != null && res.status === 200) data = data.slice(offset, offset + length);
      if (key) {
        const k = await crypto.subtle.importKey('raw', key, { name: 'AES-CBC' }, false, ['decrypt']);
        data = new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-CBC', iv }, k, data));
      }
    } catch (e) {
      return { ok: false, status: 0 };
    }
    if (data.byteLength === 0) return { ok: false, status: 0 };
    try {
      this.ensure();
      this.sql.exec('DELETE FROM piece WHERE off >= ?', at);
      for (let i = 0; i < data.byteLength; i += ROW) {
        this.sql.exec('INSERT INTO piece (off, data) VALUES (?, ?)', at + i, data.slice(i, i + ROW).buffer);
      }
    } catch (e) {
      return { ok: false, status: 0, full: true }; // the storage limit was reached
    }
    return { ok: true, length: data.byteLength, head: data.slice(0, 200) };
  }

  /** Keeps only the first [size] bytes. */
  truncate(size) {
    this.ensure();
    this.sql.exec('DELETE FROM piece WHERE off >= ?', size);
    this.sql.exec('UPDATE piece SET data = substr(data, 1, ? - off) WHERE off + length(data) > ?', size, size);
  }

  async wipe() {
    await this.ctx.storage.deleteAll();
  }

  /** GET /read?from=&to= : the bytes [from, to) of this shelf. */
  async fetch(request) {
    const q = new URL(request.url).searchParams;
    const from = Number(q.get('from'));
    const to = Number(q.get('to'));
    this.ensure();
    const sql = this.sql;
    let next = from;
    const stream = new ReadableStream({
      pull(controller) {
        if (next >= to) return controller.close();
        const row = sql.exec('SELECT off, data FROM piece WHERE off <= ? ORDER BY off DESC LIMIT 1', next).toArray()[0];
        if (!row || row.off + row.data.byteLength <= next) return controller.error(new Error('data is gone'));
        const end = Math.min(row.data.byteLength, to - row.off);
        controller.enqueue(new Uint8Array(row.data.slice(next - row.off, end)));
        next = row.off + end;
      },
    });
    return new Response(stream);
  }
}

/** The whole body, or null when it is longer than [limit]. */
async function readLimited(res, limit) {
  if (res.headers.get('content-length')) {
    const buf = new Uint8Array(await res.arrayBuffer());
    return buf.byteLength > limit ? null : buf;
  }
  const parts = [];
  let total = 0;
  for await (const chunk of res.body) {
    total += chunk.byteLength;
    if (total > limit) return null;
    parts.push(chunk);
  }
  const all = new Uint8Array(total);
  let at = 0;
  for (const p of parts) {
    all.set(p, at);
    at += p.byteLength;
  }
  return all;
}
