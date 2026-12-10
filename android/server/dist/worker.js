// annotator/functions/_ingest-auth.js
var TTL_MS = 60 * 60 * 1e3;
var configured = (env) => typeof env.INGEST_SIGNING_KEY === "string" && env.INGEST_SIGNING_KEY.length >= 32 && !!env.CR_VIDEOS;
var json = (status, body) => Response.json(body, {
  status,
  headers: { "Cache-Control": "no-store" }
});
var encoder = new TextEncoder();
var encode = (bytes) => btoa(String.fromCharCode(...bytes)).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
var decode = (value) => Uint8Array.from(atob(value.replaceAll("-", "+").replaceAll("_", "/")), (c) => c.charCodeAt(0));
async function signingKey(env) {
  return crypto.subtle.importKey(
    "raw",
    encoder.encode(env.INGEST_SIGNING_KEY),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"]
  );
}
async function issue(env, sessionId) {
  const expiresAt = Date.now() + TTL_MS;
  const payload = encode(encoder.encode(JSON.stringify({ v: 1, sessionId, expiresAt })));
  const signature = await crypto.subtle.sign("HMAC", await signingKey(env), encoder.encode(payload));
  return { sessionId, expiresAt, expiresIn: TTL_MS / 1e3, token: `${payload}.${encode(new Uint8Array(signature))}` };
}
async function verify(env, authorization) {
  try {
    if (!authorization?.startsWith("Bearer ") || authorization.length > 2048) return null;
    const parts = authorization.slice(7).split(".");
    if (parts.length !== 2 || parts.some((p) => !/^[A-Za-z0-9_-]+$/.test(p))) return null;
    const [payload, signature] = parts;
    if (!await crypto.subtle.verify("HMAC", await signingKey(env), decode(signature), encoder.encode(payload))) return null;
    const data = JSON.parse(new TextDecoder().decode(decode(payload)));
    if (data.v !== 1 || !/^[A-Za-z0-9_-]{1,128}$/.test(data.sessionId) || !Number.isSafeInteger(data.expiresAt) || data.expiresAt <= Date.now() || data.expiresAt > Date.now() + TTL_MS) return null;
    return data;
  } catch {
    return null;
  }
}

// annotator/functions/api/ingest-session.js
async function onRequest({ request, env }) {
  if (request.method !== "POST") return new Response(null, { status: 405, headers: { Allow: "POST" } });
  if (!configured(env)) return json(503, { error: "Ingesta no configurada" });
  try {
    const authorization = request.headers.get("Authorization");
    if (authorization !== null) {
      const previous = await verify(env, authorization);
      if (!previous) return json(401, { error: "Sesi\xF3n inv\xE1lida o caducada" });
      return json(201, await issue(env, previous.sessionId));
    }
    return json(201, await issue(env, crypto.randomUUID()));
  } catch {
    return json(503, { error: "No se pudo iniciar la sesi\xF3n" });
  }
}

// annotator/functions/api/ingest.js
var MAX_BYTES = 2 * 1024 * 1024;
function isJpeg(bytes) {
  if (bytes.length < 4 || bytes[0] !== 255 || bytes[1] !== 216) return false;
  let offset = 2, dimensions = false, scan = false;
  while (offset < bytes.length) {
    if (bytes[offset++] !== 255) return false;
    while (bytes[offset] === 255) offset++;
    const marker = bytes[offset++];
    if (marker === 217) return dimensions && scan && offset === bytes.length;
    if (marker === void 0 || marker === 0 || marker === 216) return false;
    if (offset + 2 > bytes.length) return false;
    const length = bytes[offset] << 8 | bytes[offset + 1];
    if (length < 2 || offset + length > bytes.length) return false;
    if ([192, 193, 194].includes(marker)) {
      if (length < 8 || length !== 8 + 3 * bytes[offset + 7]) return false;
      const height = bytes[offset + 3] << 8 | bytes[offset + 4];
      const width = bytes[offset + 5] << 8 | bytes[offset + 6];
      if (!width || !height || width > 8192 || height > 8192) return false;
      dimensions = true;
    }
    offset += length;
    if (marker === 218) {
      if (!dimensions || length < 6) return false;
      scan = true;
      while (offset < bytes.length) {
        if (bytes[offset] !== 255) {
          offset++;
          continue;
        }
        const next = bytes[offset + 1];
        if (next === 0 || next >= 208 && next <= 215) {
          offset += 2;
          continue;
        }
        if (next === 255) {
          offset++;
          continue;
        }
        break;
      }
    }
  }
  return false;
}
async function onRequest2({ request, env }) {
  if (request.method !== "POST") {
    return new Response(JSON.stringify({ error: "Usa POST" }), {
      status: 405,
      headers: { Allow: "POST", "Content-Type": "application/json", "Cache-Control": "no-store" }
    });
  }
  if (!configured(env)) return json(503, { error: "Ingesta no configurada" });
  const ticket = await verify(env, request.headers.get("Authorization"));
  if (!ticket) return json(401, { error: "Sesi\xF3n inv\xE1lida o caducada" });
  if (request.headers.get("Content-Type")?.toLowerCase() !== "image/jpeg") {
    return json(415, { error: "Se requiere Content-Type: image/jpeg" });
  }
  const session = request.headers.get("X-Session-Id") || "";
  const timestamp = request.headers.get("X-Capture-Timestamp") || "";
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(session) || !/^[1-9][0-9]{0,15}$/.test(timestamp) || !Number.isSafeInteger(Number(timestamp)) || Number(timestamp) > 864e13) {
    return json(400, { error: "Sesi\xF3n o timestamp en milisegundos inv\xE1lido" });
  }
  if (ticket.sessionId !== session) return json(403, { error: "La credencial pertenece a otra sesi\xF3n" });
  const declared = request.headers.get("Content-Length");
  if (declared !== null && (!/^[0-9]+$/.test(declared) || Number(declared) > MAX_BYTES)) {
    return json(413, { error: "El JPEG supera 2 MiB o su tama\xF1o es inv\xE1lido" });
  }
  if (!request.body) return json(400, { error: "Falta el JPEG" });
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BYTES) {
        await reader.cancel();
        return json(413, { error: "El JPEG supera 2 MiB" });
      }
      chunks.push(value);
    }
  } catch {
    return json(400, { error: "No se pudo leer el JPEG" });
  } finally {
    reader.releaseLock();
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.length;
  }
  if (!isJpeg(bytes)) return json(400, { error: "Cuerpo JPEG inv\xE1lido" });
  const key = `ingest/${session}/${timestamp}.jpg`;
  try {
    const object = await env.CR_VIDEOS.put(key, bytes, {
      // R2 evalúa esta condición de forma atómica al escribir. Nunca sobrescribir.
      onlyIf: new Headers({ "If-None-Match": "*" }),
      httpMetadata: { contentType: "image/jpeg" },
      customMetadata: { session, captureTimestamp: timestamp }
    });
    if (!object) {
      const existing = await env.CR_VIDEOS.get(key);
      if (!existing || existing.size !== bytes.length) {
        await existing?.body?.cancel();
        return json(409, { error: "La clave existe o no se pudo demostrar un reintento id\xE9ntico" });
      }
      const stored = new Uint8Array(await existing.arrayBuffer());
      if (stored.length !== bytes.length || !stored.every((value, i) => value === bytes[i])) {
        return json(409, { error: "La clave ya contiene otro JPEG" });
      }
    }
    return json(201, { key });
  } catch {
    return json(502, { error: "No se pudo guardar el JPEG en R2" });
  }
}

// worker/index.js
var index_default = {
  async fetch(request, env) {
    const path = new URL(request.url).pathname;
    if (path === "/api/ingest-session") return onRequest({ request, env });
    if (path === "/api/ingest") return onRequest2({ request, env });
    return json(404, { error: "Ruta no encontrada" });
  }
};
export {
  index_default as default
};
