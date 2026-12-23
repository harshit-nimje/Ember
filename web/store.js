// A Workers KV namespace wearing the R2 shape the worker already speaks: get, put, list, delete.
// KV has no multipart and caps a value at 25 MiB, so a big file is cut into parts kept under "blob/".
// The key the worker asks for holds only the size and the part count, which is why a file listing
// (list with a prefix) still sees one entry per file and never the parts.

const CHUNK = 20 * 1024 * 1024; // under KV's 25 MiB value limit, with room for the key and metadata
const BLOB = 'blob/';
const KEEP = 2 * 60 * 60;       // seconds; a backstop behind the worker's one-hour links

const bytesOf = v =>
  typeof v === 'string' ? new TextEncoder().encode(v)
    : v instanceof ArrayBuffer ? new Uint8Array(v)
      : ArrayBuffer.isView(v) ? new Uint8Array(v.buffer, v.byteOffset, v.byteLength)
        : null;

const streamOf = b => new ReadableStream({ start(c) { c.enqueue(b); c.close(); } });

/** The value, cut into CHUNK-sized parts. A body stream is read once, so the parts are buffered. */
const partsOf = async value => {
  const whole = bytesOf(value);
  const cut = b => {
    const out = [];
    for (let i = 0; i < b.length; i += CHUNK) out.push(b.subarray(i, i + CHUNK));
    return out;
  };
  if (whole) return whole.length ? cut(whole) : [];
  const reader = value.getReader();
  const out = [];
  let acc = [];
  let held = 0;
  const flush = () => {
    const part = new Uint8Array(held);
    let at = 0;
    for (const a of acc) { part.set(a, at); at += a.length; }
    out.push(part);
    acc = [];
    held = 0;
  };
  for (;;) {
    const { done, value: c } = await reader.read();
    if (done) break;
    let b = bytesOf(c);
    if (!b) b = new Uint8Array(c);
    while (b.length) {
      const room = CHUNK - held;
      const take = b.subarray(0, room);
      acc.push(take);
      held += take.length;
      b = b.subarray(take.length);
      if (held === CHUNK) flush();
    }
  }
  if (held) flush();
  return out;
};

export const kv = ns => {
  /** Every part key for one file, so a rewrite or a delete can clear what an earlier, longer write left. */
  const partsOfKey = async key => {
    const out = [];
    let cursor;
    do {
      const page = await ns.list({ prefix: `${BLOB}${key}/`, cursor });
      out.push(...page.keys.map(k => k.name));
      cursor = page.list_complete ? undefined : page.cursor;
    } while (cursor);
    return out;
  };

  const readParts = async (key, n) => {
    const out = [];
    for (let i = 0; i < n; i++) {
      const b = await ns.get(`${BLOB}${key}/${i}`, 'arrayBuffer');
      if (!b) throw new Error(`missing part ${i} of ${key}`);
      out.push(new Uint8Array(b));
    }
    return out;
  };

  /** Parts are fetched one at a time as the reader drains, so a 100 MB file never sits in memory whole. */
  const streamParts = (key, n) => {
    let i = 0;
    return new ReadableStream({
      async pull(c) {
        if (i >= n) return c.close();
        const b = await ns.get(`${BLOB}${key}/${i}`, 'arrayBuffer');
        if (!b) return c.error(new Error(`missing part ${i} of ${key}`));
        c.enqueue(new Uint8Array(b));
        i++;
      },
    });
  };

  /** Small values only: text() is used for a code or a marker, never for file bytes. */
  const joinParts = async (key, n) => {
    const parts = await readParts(key, n);
    const out = new Uint8Array(parts.reduce((a, p) => a + p.length, 0));
    let at = 0;
    for (const p of parts) { out.set(p, at); at += p.length; }
    return out;
  };

  return {
    async get(key) {
      const got = await ns.getWithMetadata(key, 'arrayBuffer');
      if (!got || got.value === null) return null;
      const meta = got.metadata || {};
      const n = meta.n || 1;
      const value = got.value ? new Uint8Array(got.value) : new Uint8Array(0);
      return {
        size: meta.s ?? value.byteLength,
        uploaded: new Date(meta.u || 0),
        body: n === 1 ? streamOf(value) : streamParts(key, n),
        text: async () => new TextDecoder().decode(n === 1 ? value : await joinParts(key, n)),
      };
    },

    async put(key, value) {
      const parts = await partsOf(value);
      const size = parts.reduce((n, p) => n + p.length, 0);
      // A shorter write must not leave parts of a longer one behind.
      const old = await partsOfKey(key);
      if (old.length) await ns.delete(old);
      if (parts.length > 1)
        await Promise.all(parts.map((p, i) => ns.put(`${BLOB}${key}/${i}`, p, { expirationTtl: KEEP })));
      await ns.put(key, parts.length === 1 ? parts[0] : '', {
        expirationTtl: KEEP,
        metadata: { s: size, u: Date.now(), n: parts.length || 1 },
      });
    },

    async list({ prefix = '', cursor } = {}) {
      const page = await ns.list({ prefix, cursor, limit: 1000 });
      return {
        objects: page.keys
          .filter(k => !k.name.startsWith(BLOB))
          .map(k => ({ key: k.name, size: k.metadata?.s ?? 0, uploaded: new Date(k.metadata?.u ?? 0) })),
        truncated: !page.list_complete,
        cursor: page.cursor,
      };
    },

    async delete(keys) {
      const list = [keys].flat();
      const parts = (await Promise.all(list.map(partsOfKey))).flat();
      const all = [...list, ...parts];
      if (all.length) await ns.delete(all);
    },
  };
};
