import assert from 'node:assert/strict';

// Simula el check-and-write atómico de R2, sin await entre ambos pasos.
export function memoryBucket() {
  const objects = new Map();
  const writes = [];
  return {
    objects, writes,
    async put(key, bytes, options) {
      assert.equal(options.onlyIf.get('If-None-Match'), '*');
      assert.match(key, /^ingest\/[A-Za-z0-9_-]+\/[0-9]+\.jpg$/);
      if (objects.has(key)) return null;
      objects.set(key, { bytes: Buffer.from(bytes), options });
      writes.push([key, bytes, options]);
      return { key };
    },
    async get(key) {
      const stored = objects.get(key);
      if (!stored) return null;
      const response = new Response(stored.bytes);
      return { size: stored.bytes.length, body: response.body, arrayBuffer: () => response.arrayBuffer() };
    },
  };
}
