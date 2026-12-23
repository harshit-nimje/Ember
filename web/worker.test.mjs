import assert from 'node:assert';
import w from './worker.js';

const store = new Map();
const obj = (key, v) => ({ key, size: v.body.length, uploaded: v.at, body: v.body });
const env = { UPLOAD_KEY: 'k', BUCKET: {
  put: async (k, b) => store.set(k, { body: Buffer.from(await new Response(b).arrayBuffer()), at: new Date() }),
  get: async k => store.has(k) ? obj(k, store.get(k)) : null,
  list: async ({ prefix }) => ({ objects: [...store].filter(([k]) => k.startsWith(prefix)).map(([k, v]) => obj(k, v)) }),
} };
const id = 'a'.repeat(32);
const go = (path, init) => w.fetch(new Request('https://x' + path, init), env);
const put = key => go(`/u/${id}/0/my%20%3Cpic%3E.jpg`,
  { method: 'PUT', body: 'hello', headers: { 'x-ember-key': key, 'content-length': '5' } });

assert.equal((await put('wrong')).status, 401);
assert.equal((await put('k')).status, 201);
const page = await (await go(`/d/${id}`)).text();
assert(page.includes('my &#60;pic&#62;.jpg') && !page.includes('<pic>'));
const file = await go(page.match(/href="([^"]+)"/)[1]);
assert.equal(await file.text(), 'hello');
assert(file.headers.get('content-disposition').startsWith('attachment'));
for (const v of store.values()) v.at = new Date(0);
assert.equal((await go(`/d/${id}`)).status, 404);
store.set('x', { body: { length: 2 ** 31 }, at: new Date() });
assert.equal((await put('k')).status, 429);
console.log('ok');
