import { test } from 'node:test';
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import bundle from '../dist/worker.js';
import { memoryBucket } from './memory-bucket.mjs';
import { checkRemote } from '../scripts/check-remote.mjs';
globalThis.crypto ??= webcrypto;

test('script remoto contra bundle simulado: sesión, subida, renovación, duplicado, conflicto y firma inválida', async () => {
  const bucket = memoryBucket();
  const env = { CR_VIDEOS: bucket, INGEST_SIGNING_KEY: 'test-only-signing-key-at-least-32-characters' };
  const result = await checkRemote('https://example.test/api/ingest', (url, init) => {
    assert.equal(init.redirect, 'error');
    assert.ok(init.signal);
    return bundle.fetch(new Request(url, init), env);
  });
  assert.equal(bucket.writes.length, 1);
  assert.equal(bucket.objects.has(result.key), true);
  assert.equal(bucket.objects.has(result.rejectedKey), false);
  assert.match(result.sha256, /^[a-f0-9]{64}$/);
  assert.ok(!('token' in result));
});
test('script rechaza URL insegura o ambigua antes de hacer peticiones', async () => {
  for (const url of ['http://example.test', 'https://user:secret@example.test', 'https://example.test/wrong', 'https://example.test/?token=secret']) {
    await assert.rejects(checkRemote(url, () => assert.fail('No debe acceder a red')));
  }
});
