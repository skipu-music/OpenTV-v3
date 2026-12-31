// The Android app installs this server into a viewer's own account (android/.../cloud/CloudSetup.kt) from the files
// in src/ and from wrangler.jsonc. It only knows what is checked here: extend the app before adding anything else.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';

const root = new URL('..', import.meta.url);
const text = readFileSync(new URL('wrangler.jsonc', root), 'utf8');
const config = JSON.parse(text.replace(/^\s*\/\/.*$/gm, ''));

test('wrangler.jsonc holds only what the app can carry out', () => {
  const known = ['name', 'main', 'compatibility_date', 'workers_dev', 'preview_urls', 'durable_objects', 'migrations'];
  assert.deepEqual(Object.keys(config).filter((k) => !known.includes(k)), []);
  assert.deepEqual(Object.keys(config.durable_objects), ['bindings']);
  for (const step of config.migrations) assert.deepEqual(Object.keys(step), ['tag', 'new_sqlite_classes']);
});

test('the server is plain files the app can upload as they are', () => {
  const files = readdirSync(new URL('src', root));
  assert.ok(files.every((f) => f.endsWith('.js')), files.join());
  for (const file of files) {
    const source = readFileSync(new URL(`src/${file}`, root), 'utf8');
    const imports = [...source.matchAll(/^\s*(?:import|export)\b[^'\n]*\bfrom\s+'([^']+)'/gm), ...source.matchAll(/\bimport\(\s*'([^']+)'/g)];
    for (const [, from] of imports) {
      assert.ok(from.startsWith('cloudflare:') || (from.startsWith('./') && files.includes(from.slice(2))), `${file} imports ${from}`);
    }
  }
});
