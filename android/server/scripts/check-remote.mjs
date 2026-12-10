import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';

export async function checkRemote(value, fetchImpl = fetch) {
  const base = new URL(value);
  assert.equal(base.protocol, 'https:', 'Usa una URL HTTPS');
  assert.ok(!base.username && !base.password && !base.search && !base.hash, 'URL sin credenciales, query ni fragmento');
  assert.ok(['/', '/api/ingest'].includes(base.pathname), 'Usa el origen o la URL terminada en /api/ingest');
  const jpeg = await readFile(new URL('../tests/fixture.jpg', import.meta.url));
  async function post(path, headers = {}, body) {
    return fetchImpl(new URL(path, base.origin), {
      method: 'POST', headers, body, redirect: 'error', signal: AbortSignal.timeout(30000),
    });
  }
  const created = await post('/api/ingest-session');
  assert.equal(created.status, 201, 'Inicio de sesión: se esperaba 201');
  const ticket = await created.json();
  assert.match(ticket.sessionId, /^[A-Za-z0-9_-]{1,128}$/);
  assert.equal(typeof ticket.token, 'string');
  assert.equal(ticket.expiresIn, 3600);
  const timestamp = String(Date.now());
  const key = `ingest/${ticket.sessionId}/${timestamp}.jpg`;
  const headers = {
    Authorization: `Bearer ${ticket.token}`, 'Content-Type': 'image/jpeg',
    'X-Session-Id': ticket.sessionId, 'X-Capture-Timestamp': timestamp,
  };
  const upload = () => post('/api/ingest', headers, jpeg);
  const first = await upload();
  assert.equal(first.status, 201, 'Subida: se esperaba 201');
  assert.equal((await first.json()).key, key);
  const renewal = await post('/api/ingest-session', { Authorization: headers.Authorization });
  assert.equal(renewal.status, 201, 'Renovación: se esperaba 201');
  const renewed = await renewal.json();
  assert.equal(renewed.sessionId, ticket.sessionId);
  assert.equal(typeof renewed.token, 'string');
  headers.Authorization = `Bearer ${renewed.token}`;
  const retry = await upload();
  assert.equal(retry.status, 201, 'Reintento idéntico: se esperaba 201');
  assert.equal((await retry.json()).key, key);
  // COM válido: otro JPEG bajo la misma clave debe ser rechazado.
  const other = Buffer.concat([jpeg.subarray(0, -2), Buffer.from([255, 254, 0, 3, 65, 255, 217])]);
  assert.equal((await post('/api/ingest', headers, other)).status, 409, 'Conflicto: se esperaba 409');
  const invalidTimestamp = String(Number(timestamp) + 1);
  assert.equal((await post('/api/ingest', {
    ...headers, Authorization: 'Bearer invalid', 'X-Capture-Timestamp': invalidTimestamp,
  }, jpeg)).status, 401, 'Credencial inválida: se esperaba 401');
  return {
    sessionId: ticket.sessionId, key, bytes: jpeg.length,
    sha256: createHash('sha256').update(jpeg).digest('hex'),
    rejectedKey: `ingest/${ticket.sessionId}/${invalidTimestamp}.jpg`,
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const result = await checkRemote(process.argv[2]);
    console.log(JSON.stringify(result, null, 2));
    console.log('Comprueba en R2 el JPEG y su SHA-256; rejectedKey no debe existir. Se conserva el objeto de prueba.');
  } catch {
    // No imprimir respuestas, errores de fetch ni valores que puedan incluir credenciales.
    console.error('Comprobación fallida. Revisa la URL HTTPS, el despliegue y los bindings. No se borró ningún objeto.');
    process.exitCode = 1;
  }
}
