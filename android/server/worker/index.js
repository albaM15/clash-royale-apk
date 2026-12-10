import { onRequest as session } from '../annotator/functions/api/ingest-session.js';
import { onRequest as ingest } from '../annotator/functions/api/ingest.js';
import { json } from '../annotator/functions/_ingest-auth.js';

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname;
    if (path === '/api/ingest-session') return session({ request, env });
    if (path === '/api/ingest') return ingest({ request, env });
    return json(404, { error: 'Ruta no encontrada' });
  },
};
