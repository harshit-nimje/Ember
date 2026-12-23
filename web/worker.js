// Temporary drop: Android PUTs files, an iPhone opens /d/<id> and downloads them.
const TTL = 60 * 60 * 1000;          // links die after an hour; the bucket lifecycle rule deletes the bytes
const MAX = 100 * 1024 * 1024;       // shortcut: one request per file (Workers body limit), use multipart for bigger

const QUOTA = 2 * 1024 * 1024 * 1024; // whole bucket: the upload key ships in the APK, so cap the bill
// shortcut: one list page (1000 objects) and parallel uploads can overshoot; count in a Durable Object if abused
const full = async (bucket, size) => {
  const { objects, truncated } = await bucket.list({ prefix: '' });
  return truncated || objects.reduce((n, o) => n + o.size, size) > QUOTA;
};

const esc = s => s.replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
const enc = s => encodeURIComponent(s).replace(/['()*]/g, c => '%' + c.charCodeAt(0).toString(16));
// Formats safe to show inline (never SVG or HTML).
const IMG = { jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', heic: 'image/heic' };
const kindOf = name => IMG[name.split('.').pop().toLowerCase()];
const say = (text, status) => new Response(text, { status });

export default {
  async fetch(req, env) {
    const m = new URL(req.url).pathname.match(/^\/(u|d|f)\/([0-9a-f]{32})(?:\/(\d{1,3})\/([^/]+))?$/);
    if (!m) return say('not found', 404);
    const [, kind, id, n, raw] = m;
    let name;
    try { name = raw && decodeURIComponent(raw); } catch { return say('bad name', 400); }
    const fresh = o => Date.now() - o.uploaded.getTime() < TTL;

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
