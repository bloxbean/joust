import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { build } from '@julclang/joust';

// Build separately because both templates define app.Counter.
for (const [lang, template] of [['java', 'template'], ['jsc', 'variants/jsc']]) {
  const src = `../../create-joust/${template}/contracts`;
  const out = `build/${lang}`;
  const result = await build({ src, out });
  assert.ok(result.ok, JSON.stringify(result.diagnostics));
}

for (const file of ['Counter.json', 'Counter.js', 'Counter.d.ts']) {
  const read = lang => readFileSync(`build/${lang}/${file}`, 'utf8');
  assert.equal(read('java'), read('jsc'), `The templates disagree on ${file}`);
}
