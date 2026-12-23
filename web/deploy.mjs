// One command to put the worker live: make the KV namespace, write its id into wrangler.jsonc, deploy.
//   node deploy.mjs          do it
//   node deploy.mjs --dry    show what it would do, change nothing
// The id is the step that goes wrong by hand: the namespace is created with a random id, and a placeholder
// left in wrangler.jsonc fails the deploy with a 401 from the API.
import { execSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const CFG = join(here, 'wrangler.jsonc');
const TITLE = 'ember-kv';
const dry = process.argv.includes('--dry');

const wrangler = args => {
  const cmd = `npx wrangler ${args} 2>&1`;
  if (dry) return `(dry) ${cmd}`;
  try {
    return execSync(cmd, { cwd: here, encoding: 'utf8' });
  } catch (e) {
    return `${e.stdout || ''}${e.stderr || ''}`;
  }
};

const say = text => process.stdout.write(text.endsWith('\n') ? text : text + '\n');

/** The id from `kv namespace create`, or from the list when the namespace is already there. */
const idFor = () => {
  const made = wrangler(`kv namespace create ${TITLE}`);
  say(made.trim());
  const fresh = made.match(/[0-9a-f]{32}/);
  if (fresh) return fresh[0];
  const listed = wrangler('kv namespace list');
  let namespaces = [];
  try {
    namespaces = JSON.parse(listed.slice(listed.indexOf('[')));
  } catch {
    say(`Could not read the namespace list:\n${listed.trim()}`);
    return null;
  }
  const found = namespaces.find(n => n.title === TITLE) || namespaces.find(n => n.title.includes(TITLE));
  if (found) say(`Using the namespace that already exists: ${found.title}`);
  return found?.id ?? null;
};

const writeId = id => {
  const text = readFileSync(CFG, 'utf8');
  const next = text.replace(/("kv_namespaces"\s*:\s*\[\s*\{[^}]*?"id"\s*:\s*)"[^"]*"/, `$1"${id}"`);
  if (next === text) {
    say('Could not find a kv_namespaces id in wrangler.jsonc to replace.');
    return false;
  }
  if (!dry) writeFileSync(CFG, next);
  say(`wrangler.jsonc: KV id set to ${id}`);
  return true;
};

const id = dry ? '00000000000000000000000000000000' : idFor();
if (!id) {
  say(`\nNo namespace id. Run this once by hand to see the real error:\n  npx wrangler kv namespace create ${TITLE}`);
  process.exit(1);
}
if (!writeId(id)) process.exit(1);

say('\n' + wrangler('deploy').trim());
say(`
Next, once:
  npx wrangler secret put UPLOAD_KEY     (only if "wrangler secret list" does not already show it)
  dashboard -> the worker -> Settings -> Domains & Routes -> enable workers.dev, so the iPhone has a URL
Then set the repo secret EMBER_LINK_BASE to that URL and rebuild the APK if it changed.`);
