import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { onRequest as pagesSession } from '../annotator/functions/api/ingest-session.js';
import { issue, TTL_MS } from '../annotator/functions/_ingest-auth.js';
import { onRequest as pagesIngest } from '../annotator/functions/api/ingest.js';
import source from '../worker/index.js';
import bundle from '../dist/worker.js';
import { memoryBucket } from './memory-bucket.mjs';
globalThis.crypto ??= webcrypto;
const jpeg = await readFile(new URL('./fixture.jpg', import.meta.url));
const timestamp = '1794580000000';
for (const [name, onRequest, createSession] of [
  ['Pages', pagesIngest, pagesSession],
  ['Worker fuente', ctx => source.fetch(ctx.request, ctx.env), ctx => source.fetch(ctx.request, ctx.env)],
  ['Worker compilado', ctx => bundle.fetch(ctx.request, ctx.env), ctx => bundle.fetch(ctx.request, ctx.env)],
]) describe(name, () => {
async function setup() {
  const bucket = memoryBucket();
  const writes = bucket.writes;
  const env = { INGEST_SIGNING_KEY: 'test-only-signing-key-at-least-32-characters', CR_VIDEOS: bucket };
  const ticket = await issue(env, 'session_01-test');
  async function send({ method = 'POST', headers = {}, body = jpeg, ...options } = {}) {
    return onRequest({ env, request: new Request('https://example.test/api/ingest', {
      method, headers: { Authorization: `Bearer ${ticket.token}`, 'Content-Type': 'image/jpeg',
        'X-Session-Id': 'session_01-test', 'X-Capture-Timestamp': timestamp, ...headers },
      ...(method === 'POST' ? { body } : {}), ...options,
    }) });
  }
  return { writes, env, send, ticket };
}
test('JPEG válido, contrato exacto y reintentos usan la misma clave', async () => {
  const { writes, send } = await setup();
  for (let i = 0; i < 2; i++) {
    const response = await send();
    assert.equal(response.status, 201);
    assert.deepEqual(await response.json(), { key: `ingest/session_01-test/${timestamp}.jpg` });
  }
  assert.equal(writes.length, 1);
  assert.deepEqual(Buffer.from(writes[0][1]), jpeg);
  assert.equal(writes[0][2].httpMetadata.contentType, 'image/jpeg');
});
for (const value of ['', 'Bearer wrong', 'Basic test-only-token']) {
  test(`autenticación rechazada: ${value || 'ausente'}`, async () => {
    const { writes, send } = await setup();
    assert.equal((await send({ headers: { Authorization: value } })).status, 401);
    assert.equal(writes.length, 0);
  });
}
for (const headers of [
  { 'X-Session-Id': '../escape' }, { 'X-Session-Id': 'a'.repeat(129) },
  { 'X-Capture-Timestamp': '1.2' }, { 'X-Capture-Timestamp': '-1' },
  { 'X-Capture-Timestamp': '9007199254740992' }, { 'X-Capture-Timestamp': '' },
]) {
  test(`identificación inválida: ${JSON.stringify(headers)}`, async () => {
    const { writes, send } = await setup();
    assert.equal((await send({ headers })).status, 400);
    assert.equal(writes.length, 0);
  });
}
test('rechaza tipo, JPEG falso y truncado sin escribir', async () => {
  const { writes, send } = await setup();
  assert.equal((await send({ headers: { 'Content-Type': 'text/plain' } })).status, 415);
  for (const body of ['fake', jpeg.subarray(0, jpeg.length - 2), new Uint8Array([255,216,255,217])]) {
    assert.equal((await send({ body })).status, 400);
  }
  assert.equal(writes.length, 0);
});
test('limita tamaño declarado y real incluso sin Content-Length', async () => {
  const { writes, send } = await setup();
  assert.equal((await send({ headers: { 'Content-Length': '2097153' } })).status, 413);
  const body = new ReadableStream({ start(controller) {
    controller.enqueue(new Uint8Array(2 * 1024 * 1024));
    controller.enqueue(new Uint8Array(1)); controller.close();
  } });
  assert.equal((await send({ body, duplex: 'half' })).status, 413);
  assert.equal(writes.length, 0);
});
test('método, configuración y error R2', async () => {
  const { env, send } = await setup();
  assert.equal((await send({ method: 'GET' })).status, 405);
  env.CR_VIDEOS.put = async () => { throw new Error('private details'); };
  const response = await send();
  assert.equal(response.status, 502);
  assert.doesNotMatch(await response.text(), /private details/);
  env.CR_VIDEOS.put = async () => null;
  assert.equal((await send()).status, 409);
  delete env.INGEST_SIGNING_KEY;
  assert.equal((await send()).status, 503);
});

test('sesión pública automática, IDs únicos y renovación autenticada', async () => {
  const { env } = await setup();
  const request = authorization => new Request('https://example.test/api/ingest-session', {
    method: 'POST', headers: authorization ? { Authorization: authorization } : {},
  });
  const response = await createSession({ env, request: request() });
  assert.equal(response.status, 201);
  assert.equal(response.headers.get('Cache-Control'), 'no-store');
  const first = await response.json();
  assert.ok(first.token);
  assert.ok(first.expiresAt > Date.now());
  const second = await (await createSession({ env, request: request() })).json();
  assert.notEqual(first.sessionId, second.sessionId);
  const renewal = await createSession({ env, request: request(`Bearer ${first.token}`) });
  assert.equal(renewal.status, 201);
  assert.equal((await renewal.json()).sessionId, first.sessionId);
  assert.equal((await createSession({ env, request: request('Bearer forged') })).status, 401);
});
test('la credencial no autoriza otra sesión ni acepta firmas alteradas o caducadas', async () => {
  const { env, send, writes, ticket } = await setup();
  assert.equal((await send({ headers: { 'X-Session-Id': 'another-session' } })).status, 403);
  const [payload, signature] = ticket.token.split('.');
  const altered = (signature[0] === 'A' ? 'B' : 'A') + signature.slice(1);
  assert.equal((await send({ headers: { Authorization: `Bearer ${payload}.${altered}` } })).status, 401);
  const realNow = Date.now;
  try {
    Date.now = () => realNow() - TTL_MS - 1000;
    const expired = await issue(env, 'session_01-test');
    Date.now = realNow;
    assert.equal((await send({ headers: { Authorization: `Bearer ${expired.token}` } })).status, 401);
    assert.equal((await createSession({ env, request: new Request('https://example.test/api/ingest-session', {
      method: 'POST', headers: { Authorization: `Bearer ${expired.token}` },
    }) })).status, 401);
  } finally { Date.now = realNow; }
  assert.equal(writes.length, 0);
});

test('la sesión emitida automáticamente permite subir el JPEG', async () => {
  const { env, send, writes } = await setup();
  const response = await createSession({ env, request: new Request('https://example.test/api/ingest-session', { method: 'POST' }) });
  const ticket = await response.json();
  assert.equal(ticket.expiresIn, 3600);
  const upload = await send({ headers: { Authorization: `Bearer ${ticket.token}`, 'X-Session-Id': ticket.sessionId } });
  assert.equal(upload.status, 201);
  assert.equal(writes[0][0], `ingest/${ticket.sessionId}/${timestamp}.jpg`);
});

test('conflicto de igual tamaño conserva bytes y metadatos originales', async () => {
  const { env, send, writes } = await setup();
  assert.equal((await send()).status, 201);
  const original = env.CR_VIDEOS.objects.get(writes[0][0]);
  // Añadir un segmento COM válido antes de EOI, con dos comentarios de igual tamaño.
  const comment = value => Buffer.concat([jpeg.subarray(0, -2), Buffer.from([255,254,0,3,value,255,217])]);
  const headers = { 'X-Capture-Timestamp': '1794580000001' };
  assert.equal((await send({ headers, body: comment(65) })).status, 201);
  const key = `ingest/session_01-test/${headers['X-Capture-Timestamp']}.jpg`;
  const stored = env.CR_VIDEOS.objects.get(key);
  assert.equal((await send({ headers, body: comment(66) })).status, 409);
  assert.strictEqual(env.CR_VIDEOS.objects.get(key), stored);
  assert.deepEqual(stored.bytes, comment(65));
  assert.strictEqual(env.CR_VIDEOS.objects.get(writes[0][0]), original);
  assert.equal((await send({ headers, body: jpeg })).status, 409);
  assert.equal(writes.length, 2);
});
test('peticiones concurrentes crean un solo objeto; reintentos tras respuesta perdida', async () => {
  const { env, send, writes } = await setup();
  const replies = await Promise.all(Array.from({ length: 8 }, () => send()));
  assert.deepEqual(replies.map(r => r.status), Array(8).fill(201));
  assert.equal(writes.length, 1);
  const original = env.CR_VIDEOS.objects.get(writes[0][0]);
  assert.equal((await send()).status, 201);
  assert.strictEqual(env.CR_VIDEOS.objects.get(writes[0][0]), original);
});
test('dos JPEG distintos concurrentes conservan al ganador', async () => {
  const { send, writes, env } = await setup();
  const other = Buffer.concat([jpeg.subarray(0, -2), Buffer.from([255,254,0,3,65,255,217])]);
  const replies = await Promise.all([send(), send({ body: other })]);
  assert.deepEqual(replies.map(r => r.status).sort(), [201, 409]);
  assert.equal(writes.length, 1);
  assert.deepEqual(env.CR_VIDEOS.objects.get(writes[0][0]).bytes, replies[0].status === 201 ? jpeg : other);
});
test('sin prueba de igualdad no confirma; fallo de lectura no expone detalles', async () => {
  const { env, send, writes } = await setup();
  env.CR_VIDEOS.put = async () => null;
  assert.equal((await send()).status, 409);
  env.CR_VIDEOS.get = async () => { throw new Error('private details'); };
  const response = await send();
  assert.equal(response.status, 502);
  assert.doesNotMatch(await response.text(), /private details/);
  assert.equal(writes.length, 0);
});
test('sesión rechaza métodos, configuración incompleta y renovación inválida', async () => {
  const { env, ticket } = await setup();
  for (const method of ['GET', 'DELETE', 'OPTIONS']) {
    const r = await createSession({ env, request: new Request('https://example.test/api/ingest-session', { method }) });
    assert.equal(r.status, 405);
    assert.equal(r.headers.get('Allow'), 'POST');
  }
  const req = authorization => new Request('https://example.test/api/ingest-session', { method: 'POST', headers: { Authorization: authorization } });
  assert.equal((await createSession({ env, request: req('Bearer forged') })).status, 401);
  env.INGEST_SIGNING_KEY = 'short';
  assert.equal((await createSession({ env, request: req(`Bearer ${ticket.token}`) })).status, 503);
});
});
for (const [name, worker] of [['fuente', source], ['compilado', bundle]]) {
  test(`Worker ${name}: rutas desconocidas no usan almacenamiento ni emiten sesiones`, async () => {
    for (const path of ['/', '/api/ingest/', '/api/ingest-session/', '/api/other']) {
      const r = await worker.fetch(new Request(`https://example.test${path}`, { method: 'POST' }), {});
      assert.equal(r.status, 404);
      assert.equal(r.headers.get('Cache-Control'), 'no-store');
    }
  });
}
