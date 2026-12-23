// Temporary drop: Android PUTs files, an iPhone opens /d/<id> and downloads them.
import { kv } from './store.js';     // Workers KV, wearing the R2 shape used below; parts of a big file expire on their own
const TTL = 60 * 60 * 1000;          // links die after an hour; KV expiry two hours after the write clears the bytes
const MAX = 100 * 1024 * 1024;       // shortcut: one request per file (Workers body limit), use multipart for bigger

const QUOTA = 800 * 1024 * 1024;     // whole store: the upload key ships in the APK, so cap the bill (KV free plan holds 1 GB)
// shortcut: parallel uploads can overshoot, and this lists every key; count in a Durable Object if busy
const full = async (bucket, size) => {
  let total = size, cursor;
  do {
    const page = await bucket.list({ prefix: '', cursor });
    total += page.objects.reduce((n, o) => n + o.size, 0);
    cursor = page.truncated ? page.cursor : undefined;
  } while (cursor);
  return total > QUOTA;
};

const esc = s => s.replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
const enc = s => encodeURIComponent(s).replace(/['()*]/g, c => '%' + c.charCodeAt(0).toString(16));
// Formats safe to show inline (never SVG or HTML).
const IMG = { jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', heic: 'image/heic' };
const kindOf = name => IMG[name.split('.').pop().toLowerCase()];
const say = (text, status) => new Response(text, { status });

// iPhone -> Android. The phone opens an inbox; the iPhone reaches it by tap (URL) or a 6-digit code.
// A guessed code can only offer files: the phone asks before saving any.
const INBOX = 10 * 60 * 1000;
const MAX_FILES = 20;
const live = (o, ttl) => o && Date.now() - o.uploaded.getTime() < ttl;
const html = (body, status = 200) => new Response(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>Ember</title>
<style>:root{color-scheme:light dark}body{font:17px/1.4 Georgia,serif;max-width:30rem;margin:0 auto;padding:3rem 1.5rem}h1{font-weight:300;font-style:italic}input,button{font:inherit;padding:.8rem;margin:.5rem 0;width:100%;box-sizing:border-box}</style><h1>ember</h1>${body}`,
  { status, headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer',
    'content-security-policy': "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; form-action 'self'" } });
const codeForm = (note = '', status = 200) => html(`<p>${note || 'Type the code on the Android phone.'}</p><form action="/s"><input name="code" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" required><button>next</button></form>`, status);
const sendPage = id => html(`<p>Pick files for the Android phone. 100 MB each.</p><input type="file" id="f" multiple><button id="go">send</button><p id="s"></p><script>
go.onclick = async () => {
  const files = [...f.files];
  if (!files.length || files.length > ${MAX_FILES} || files.some(x => !x.size || x.size > ${MAX})) { s.textContent = 'Pick 1 to ${MAX_FILES} files, each under 100 MB.'; return; }
  go.disabled = true;
  try {
    for (const [i, x] of files.entries()) {
      s.textContent = 'sending ' + (i + 1) + ' of ' + files.length;
      if (!(await fetch('/s/${id}/' + i + '/' + encodeURIComponent(x.name), { method: 'PUT', body: x })).ok) throw 0;
    }
    if (!(await fetch('/s/${id}/done?count=' + files.length, { method: 'POST' })).ok) throw 0;
    s.textContent = 'Sent. Accept on the Android phone.';
  } catch { s.textContent = 'Failed. Try again.'; go.disabled = false; }
};
</script>`);

async function inbox(req, env, url) {
  const path = url.pathname;
  const keyed = env.UPLOAD_KEY && req.headers.get('x-ember-key') === env.UPLOAD_KEY;
  const open = async id => live(await env.BUCKET.get(`in/${id}`), INBOX) && !(await env.BUCKET.get(`done/${id}`));

  if (path === '/r' && req.method === 'POST') {
    if (!keyed) return say('no', 401);
    const id = crypto.randomUUID().replaceAll('-', '');
    let code;
    do code = String(crypto.getRandomValues(new Uint32Array(1))[0] % 1e6).padStart(6, '0');
    while (live(await env.BUCKET.get(`code/${code}`), INBOX));
    await env.BUCKET.put(`in/${id}`, '1');
    await env.BUCKET.put(`code/${code}`, id);
    return Response.json({ id, code }, { status: 201 });
  }
  let m = path.match(/^\/r\/([0-9a-f]{32})$/);
  if (m) {
    if (!keyed) return say('no', 401);
    const done = !!(await env.BUCKET.get(`done/${m[1]}`));
    const files = done ? (await env.BUCKET.list({ prefix: `${m[1]}/` })).objects.map(o => {
      const [, i, ...rest] = o.key.split('/');
      return { i: Number(i), name: rest.join('/'), size: o.size };
    }).sort((a, b) => a.i - b.i) : [];
    return Response.json({ done, files });
  }
  if (req.method === 'GET' && (path === '/' || path === '/s')) {
    const code = url.searchParams.get('code');
    if (!code) return codeForm();
    if (env.CODES && !(await env.CODES.limit({ key: req.headers.get('cf-connecting-ip') || '' })).success)
      return codeForm('Too many tries. Wait a minute.', 429);
    const o = /^\d{6}$/.test(code) && await env.BUCKET.get(`code/${code}`);
    const id = live(o, INBOX) && await o.text();
    if (!id || !(await open(id))) return codeForm('No phone with that code. Check it and try again.', 404);
    return Response.redirect(`${url.origin}/s/${id}`, 302);
  }
  m = path.match(/^\/s\/([0-9a-f]{32})(?:\/(done|\d{1,2}\/[^/]+))?$/);
  if (!m) return null;
  const [, id, rest] = m;
  if (!(await open(id))) return codeForm('That link has closed. Ask the phone for a new code.', 404);
  if (!rest) return req.method === 'GET' ? sendPage(id) : say('not allowed', 405);
  if (rest === 'done') {
    if (req.method !== 'POST') return say('not allowed', 405);
    // A retry may have picked fewer files: drop what the earlier try left behind.
    const count = Number(url.searchParams.get('count'));
    if (!(count >= 1 && count <= MAX_FILES)) return say('bad count', 400);
    const have = (await env.BUCKET.list({ prefix: `${id}/` })).objects.map(o => o.key);
    const stale = have.filter(k => Number(k.split('/')[1]) >= count);
    if (stale.length) await env.BUCKET.delete(stale);
    if (new Set(have.map(k => k.split('/')[1]).filter(i => Number(i) < count)).size !== count) return say('missing files', 409);
    await env.BUCKET.put(`done/${id}`, '1');
    return say('ok', 201);
  }
  if (req.method !== 'PUT') return say('not allowed', 405);
  const [n, raw] = rest.split('/');
  let name;
  try { name = decodeURIComponent(raw); } catch { return say('bad name', 400); }
  const size = Number(req.headers.get('content-length'));
  if (Number(n) >= MAX_FILES || name.includes('/')) return say('bad file', 400);
  if (!(size > 0 && size <= MAX)) return say('too big or empty', 413);
  if (await full(env.BUCKET, size)) return say('storage full', 429);
  const old = (await env.BUCKET.list({ prefix: `${id}/${Number(n)}/` })).objects.map(o => o.key);
  if (old.length) await env.BUCKET.delete(old);
  await env.BUCKET.put(`${id}/${Number(n)}/${name}`, req.body);
  return say('ok', 201);
}

export default {
  async fetch(req, env) {
    // Real deploys bind KV; a test may hand in BUCKET itself and skip the adapter.
    if (!env.BUCKET) env = { ...env, BUCKET: kv(env.KV) };
    const extra = await inbox(req, env, new URL(req.url));
    if (extra) return extra;
    const m = new URL(req.url).pathname.match(/^\/(u|d|f)\/([0-9a-f]{32})(?:\/(\d{1,3})\/([^/]+))?$/);
    if (!m) return say('not found', 404);
    const [, kind, id, n, raw] = m;
    let name;
    try { name = raw && decodeURIComponent(raw); } catch { return say('bad name', 400); }
    const fresh = o => Date.now() - o.uploaded.getTime() < TTL;
    // Files an iPhone sent are for the phone alone: a guessed code must not let anyone read them.
    if (kind !== 'u' && req.headers.get('x-ember-key') !== env.UPLOAD_KEY && await env.BUCKET.get(`in/${id}`))
      return say('not found', 404);

    if (kind === 'u' && req.method === 'PUT' && name) {
      if (!env.UPLOAD_KEY || req.headers.get('x-ember-key') !== env.UPLOAD_KEY) return say('no', 401);
      const size = Number(req.headers.get('content-length'));
      if (!(size > 0 && size <= MAX)) return say('too big or empty', 413);
      if (await full(env.BUCKET, size)) return say('storage full', 429);
      await env.BUCKET.put(`${id}/${n}/${name}`, req.body);
      return say('ok', 201);
    }
    if (req.method !== 'GET') return say('not allowed', 405);

    if (kind === 'f' && name) {
      const o = await env.BUCKET.get(`${id}/${n}/${name}`);
      if (!o || !fresh(o)) return say('This link has expired.', 404);
      const view = new URL(req.url).searchParams.has('view') && kindOf(name);
      return new Response(o.body, { headers: {
        'content-type': view || 'application/octet-stream',
        'content-length': String(o.size),
        'content-disposition': `${view ? 'inline' : 'attachment'}; filename*=UTF-8''${enc(name)}`,
        'x-content-type-options': 'nosniff',
        'cache-control': 'no-store',
      } });
    }
    if (kind !== 'd') return say('not found', 404);

    const files = (await env.BUCKET.list({ prefix: `${id}/` })).objects.filter(fresh)
      .map(o => { const [, i, ...rest] = o.key.split('/'); return { i: Number(i), name: rest.join('/'), size: o.size }; })
      .sort((a, b) => a.i - b.i);
    const rows = files.map(f =>
      (kindOf(f.name) ? `<img loading="lazy" alt="" src="/f/${id}/${f.i}/${enc(f.name)}?view=1">` : '') +
      `<a href="/f/${id}/${f.i}/${enc(f.name)}">${esc(f.name)}<small>${(f.size / 1048576).toFixed(1)} MB · download</small></a>`
    ).join('');
    return new Response(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>Ember</title>
<style>:root{color-scheme:light dark}body{font:17px/1.4 Georgia,serif;max-width:30rem;margin:0 auto;padding:3rem 1.5rem}
h1{font-weight:300;font-style:italic}a{display:block;padding:1rem 0;border-bottom:1px solid #8884;color:inherit;text-decoration:none;overflow-wrap:anywhere}
small{display:block;opacity:.55}img{display:block;max-width:100%;border-radius:12px;margin-top:1.5rem}</style><h1>ember</h1>${rows && '<p><small>Hold a picture to save it to Photos. Links last one hour.</small></p>'}${rows || '<p>This link has expired.</p>'}`,
      { status: files.length ? 200 : 404, headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer',
        'content-security-policy': "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'" } });
  },
};
