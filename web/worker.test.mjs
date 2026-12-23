import assert from 'node:assert';
import w from './worker.js';

const store = new Map();
const obj = (key, v) => ({ key, size: v.body.length, uploaded: v.at, body: v.body, text: async () => String(v.body) });
const env = { UPLOAD_KEY: 'k', BUCKET: {
  delete: async keys => [keys].flat().forEach(k => store.delete(k)),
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
// iPhone -> Android
store.clear();
assert.equal((await go('/r', { method: 'POST' })).status, 401);
const auth = { headers: { 'x-ember-key': 'k' } };
const box = await (await go('/r', { method: 'POST', ...auth })).json();
assert.equal((await go(`/s?code=${box.code}`)).headers.get('location'), `https://x/s/${box.id}`);
const up = n => go(`/s/${box.id}/${n}/a.txt`, { method: 'PUT', body: 'hi', headers: { 'content-length': '2' } });
assert.equal((await up(0)).status, 201);
assert.equal((await up(20)).status, 400);
assert.equal((await (await go(`/r/${box.id}`, auth)).json()).done, false);
const done = n => go(`/s/${box.id}/done?count=${n}`, { method: 'POST' });
assert.equal((await done(2)).status, 409);          // one is missing
assert.equal((await up(1)).status, 201);
assert.equal((await done(1)).status, 201);          // retry with fewer drops the extra
assert.equal((await go(`/s?code=${box.code}`)).status, 404);
assert.equal((await up(1)).status, 404);   // closed once sent
assert.deepEqual((await (await go(`/r/${box.id}`, auth)).json()).files, [{ i: 0, name: 'a.txt', size: 2 }]);
assert.equal(await (await go(`/f/${box.id}/0/a.txt`, auth)).text(), 'hi');
assert.equal((await go(`/f/${box.id}/0/a.txt`)).status, 404);
assert.equal((await go(`/d/${box.id}`)).status, 404);
env.CODES = { limit: async () => ({ success: false }) };
assert.equal((await go('/s?code=000000')).status, 429);
delete env.CODES;
// quota counts past the first list page
const list = env.BUCKET.list;
env.BUCKET.list = async ({ cursor }) => cursor ? { objects: [{ size: 2 ** 31 }] } : { objects: [], truncated: true, cursor: '1' };
assert.equal((await put('k')).status, 429);
env.BUCKET.list = list;
store.set('x', { body: { length: 2 ** 31 }, at: new Date() });
assert.equal((await put('k')).status, 429);
console.log('ok');
