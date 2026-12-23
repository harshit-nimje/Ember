// The KV store under the worker: parts, listing, deletes, and a whole upload/download through fetch.
import assert from 'node:assert';
import { createHash } from 'node:crypto';
import { kv } from './store.js';
import w from './worker.js';

const sha = b => createHash('sha256').update(Buffer.from(b)).digest('hex');

// Just enough of a KVNamespace: values, metadata, list with a cursor. Expiry is the platform's job.
const fakeKV = () => {
  const m = new Map();
  const ns = {
    async put(name, value, opts = {}) {
      const b = typeof value === 'string' ? new TextEncoder().encode(value)
        : value instanceof ArrayBuffer ? new Uint8Array(value)
          : new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
      m.set(name, { value: b, metadata: opts.metadata });
    },
    async get(name, type) {
      const e = m.get(name);
      if (!e) return null;
      return type === 'arrayBuffer' ? e.value.slice().buffer : new TextDecoder().decode(e.value);
    },
    async getWithMetadata(name) {
      const e = m.get(name);
      return e ? { value: e.value.slice().buffer, metadata: e.metadata } : { value: null, metadata: null };
    },
    async delete(keys) { [keys].flat().forEach(k => m.delete(k)); },
    async list({ prefix = '', cursor } = {}) {
      const names = [...m.keys()].filter(k => k.startsWith(prefix)).sort();
      const at = cursor ? Number(cursor) : 0;
      const done = at + 2 >= names.length;         // page of 2, so paging gets exercised
      return {
        keys: names.slice(at, at + 2).map(n => ({ name: n, metadata: m.get(n).metadata })),
        list_complete: done,
        cursor: done ? undefined : String(at + 2),
      };
    },
  };
  return { ns, m };
};

const drain = async body => Buffer.from(await new Response(body).arrayBuffer());

// --- the adapter on its own ---
{
  const { ns, m } = fakeKV();
  const s = kv(ns);

  await s.put('code/123456', 'abcd');
  const small = await s.get('code/123456');
  assert.equal(await small.text(), 'abcd');
  assert.equal(small.size, 4);
  assert(small.uploaded instanceof Date && Date.now() - small.uploaded.getTime() < 5000);
  assert.equal(await s.get('code/999999'), null);

  // 45 MB is three parts, and only the logical key shows up in a listing.
  const big = Buffer.alloc(45 * 1024 * 1024, 7);
  await s.put('a/0/big.bin', big);
  assert.deepEqual([...m.keys()].filter(k => k.startsWith('blob/a/0/big.bin/')).length, 3);
  const got = await s.get('a/0/big.bin');
  assert.equal(got.size, big.length);
  assert.equal(sha(await drain(got.body)), sha(big));

  const listed = await s.list({ prefix: 'a/' });
  assert.deepEqual(listed.objects.map(o => [o.key, o.size]), [['a/0/big.bin', big.length]]);

  // Overwriting with a smaller value must not leave the old parts behind.
  await s.put('a/0/big.bin', 'tiny');
  assert.equal([...m.keys()].filter(k => k.startsWith('blob/')).length, 0);
  assert.equal(await (await s.get('a/0/big.bin')).text(), 'tiny');

  await s.put('a/1/one.bin', Buffer.alloc(30 * 1024 * 1024, 1));
  await s.delete(['a/1/one.bin']);
  assert.equal([...m.keys()].filter(k => k.startsWith('blob/')).length, 0);
  assert.equal(await s.get('a/1/one.bin'), null);

  // A listing that pages still returns every key.
  for (let i = 0; i < 5; i++) await s.put(`p/${i}`, 'x');
  let cursor;
  const seen = [];
  do {
    const page = await s.list({ prefix: 'p/', cursor });
    seen.push(...page.objects.map(o => o.key));
    cursor = page.truncated ? page.cursor : undefined;
  } while (cursor);
  assert.deepEqual(seen.sort(), ['p/0', 'p/1', 'p/2', 'p/3', 'p/4']);
}

// --- the worker with only KV bound, the way it deploys ---
{
  const { ns } = fakeKV();
  const env = { UPLOAD_KEY: 'k', KV: ns };
  const go = (path, init) => w.fetch(new Request('https://x' + path, init), env);
  const auth = { headers: { 'x-ember-key': 'k' } };

  const box = await (await go('/r', { method: 'POST', ...auth })).json();
  const big = Buffer.alloc(45 * 1024 * 1024, 9);
  const put = await go(`/s/${box.id}/0/clip.bin`, {
    method: 'PUT', body: big, headers: { 'content-length': String(big.length) },
  });
  assert.equal(put.status, 201);

  assert.equal((await go(`/s/${box.id}/done?count=1`, { method: 'POST' })).status, 201);
  const listing = await (await go(`/r/${box.id}`, auth)).json();
  assert.deepEqual(listing.files, [{ i: 0, name: 'clip.bin', size: big.length }]);

  const file = await go(`/f/${box.id}/0/clip.bin`, auth);
  assert.equal(file.status, 200);
  assert.equal(file.headers.get('content-length'), String(big.length));
  assert.equal(sha(await drain(file.body)), sha(big));

  // An inbox id is private: the page needs the key, exactly as the phone's own link does.
  assert.equal((await go(`/d/${box.id}`)).status, 404);
  const page = await (await go(`/d/${box.id}`, auth)).text();
  assert(page.includes('clip.bin') && page.includes('45.0 MB'));
}

console.log('ok');
