# API independiente `cr-ingest`

Estado: publicado/configurado por el usuario en
`https://cr-ingest.sparkling-breeze-9a81.workers.dev`. Comprobación remota HTTP
aprobada (sesión, subida, renovación, reintento, conflicto y credencial inválida).
Pendientes inspección directa en R2 y captura/subida desde el teléfono. El plan acordado está en
[`../CONTEXTO-SUBIDA-R2.md`](../CONTEXTO-SUBIDA-R2.md).

## Compilar y probar

Desde `android/`, con Node que admita `--test-isolation=none` (se usó Node 26.13.1):

```sh
npm --prefix server ci
npm --prefix server test
```

`npm test` regenera `dist/worker.js` con esbuild 0.28.2 y ejecuta las pruebas.
Para generar solo el archivo: `npm --prefix server run build`. Se versiona el
bundle para poder usarlo directamente desde el editor del panel, sin npm ni
Wrangler allí. No contiene secretos ni necesita compatibilidad Node en Workers.
Su entrada es `worker/index.js`, que reutiliza las funciones de
`annotator/functions/`; no hay otra implementación del contrato.

## Publicar desde el panel

1. Entra con tu identidad en la cuenta de Cloudflare que contiene `cr-videos`.
   En Workers & Pages crea un Worker nuevo llamado `cr-ingest`. Si ya existe,
   comprueba primero su contenido y que pertenece a esta entrega antes de
   sustituir código. No cambies `cr-annotator` ni otros recursos.
2. En el editor de código del Worker («Edit code», si aparece con ese nombre),
   sustituye el módulo de entrada completo por el contenido de
   [`dist/worker.js`](dist/worker.js). Conserva `export default` y publica.
   Usa la fecha de compatibilidad `2026-11-27` o posterior. Si el panel presenta
   otro flujo de creación, identifica primero su editor; no conectes otro
   repositorio ni sustituyas un Worker existente para resolverlo.
3. En Bindings del Worker nuevo añade un binding de tipo R2 con nombre
   **`CR_VIDEOS`**, seleccionando el bucket **existente `cr-videos`**. Guarda los
   cambios. No crees ni recrees el bucket, ni cambies su acceso público,
   retención, ciclo de vida u otra configuración. No necesita binding D1.
4. En Settings → Variables and Secrets añade **`INGEST_SIGNING_KEY`**, tipo
   **Secret**, únicamente a este Worker. Genera 32 bytes aleatorios en tu
   terminal privada con `openssl rand -hex 32` y pega el resultado directamente
   en Cloudflare. No lo envíes por chat ni lo guardes en el repo, APK o registros.
   La clave temporal de Android la genera automáticamente el servidor.
5. Guarda/despliega los cambios del Worker. Copia su URL HTTPS de `workers.dev`.
   Un GET a `/` devuelve 404 y un GET a las rutas de API devuelve 405: es lo
   esperado. La comprobación de sesiones usa POST. Una respuesta 503 indica que
   falta el secreto válido o el binding. No hay dominio propio que configurar.

Los nombres y posiciones del panel pueden variar. Referencias oficiales:
[panel de Workers](https://developers.cloudflare.com/workers/get-started/dashboard/),
[secretos](https://developers.cloudflare.com/workers/configuration/secrets/),
[binding R2](https://developers.cloudflare.com/r2/api/workers/workers-api-usage/).
Solo se sigue el apartado del binding del bucket existente de esa guía.

## Contrato y conservación de objetos

`POST /api/ingest-session` crea una sesión anónima o renueva la misma con su
Bearer vigente. Responde 201 con `sessionId`, `token`, `expiresAt`, `expiresIn`.
`POST /api/ingest` recibe el JPEG (máximo 2 MiB), Bearer, `X-Session-Id` y
`X-Capture-Timestamp`. Conserva el contrato Android descrito en
[`../README.md`](../README.md). Rutas desconocidas responden 404.

Solo se construye `ingest/<sesión>/<timestamp>.jpg`. Toda escritura utiliza
`onlyIf: new Headers({ 'If-None-Match': '*' })`. R2 evalúa la condición al
escribir y devuelve `null` si no se cumple. Así se evita la carrera de consultar
primero y escribir después. [Referencia oficial de condiciones R2](https://developers.cloudflare.com/r2/api/workers/workers-api-reference/#conditional-operations).

Si la clave existe, se lee el objeto: solo se compara su cuerpo si el tamaño
coincide con el JPEG entrante, de hasta 2 MiB. Los bytes idénticos responden
**201 con la misma `key`**, sin cambiar contenido ni metadatos; Android puede
confirmar un reintento tras perder la respuesta. Bytes distintos, tamaño distinto
o ausencia del objeto al releer responden **409**. Un error de R2 responde
**502**. Nunca se intenta una escritura sin condición ni se borra un objeto.
No se confía en ETag ni en metadatos para demostrar igualdad. Esta protección
limita las escrituras de esta API; no modifica otros escritores del bucket.

## Comprobar el despliegue

Sustituye el host de ejemplo por la URL real confirmada en el panel:

```sh
npm --prefix server run check:remote -- https://cr-ingest.TU-SUBDOMINIO.workers.dev
```

El script obtiene una sesión nueva, sube el JPEG real `tests/fixture.jpg`,
renueva la sesión, reintenta con los mismos bytes, comprueba 409 con otro JPEG
bajo la misma clave y comprueba 401 con una credencial inválida en otra clave.
No imprime credenciales, no sigue redirecciones y no borra objetos. Si se
interrumpe puede haber guardado el JPEG: se conserva para revisión. Cada
ejecución inicia una sesión distinta.

Imprime `sessionId`, `key`, tamaño, SHA-256 del JPEG esperado y `rejectedKey`.
En el panel R2 abre/descarga `key`, comprueba su legibilidad y compara SHA-256
con `sha256sum` sobre el archivo descargado. Debe conservar los bytes del JPEG
original tras el intento de conflicto; `rejectedKey` no debe existir. El script
verifica respuestas HTTP; esta inspección verifica los objetos reales. El Worker
no expone lectura pública del dataset.

Después, en Configuración avanzada de Android usa la URL real terminada en
`/api/ingest`; la app deduce `/api/ingest-session`. Usa el APK 1.4 actual sin
cambiar aún su URL predeterminada. Autoriza MediaProjection, juega 15–30 s y
detén desde la notificación. Revisa contadores, JPEG de partida y timestamps
cercanos a 1000 ms en R2. Completa revocación, rotación, desconexión/reconexión y
renovación como indica el README de Android. La prueba local sin conexión es
independiente y no verifica R2.

La emisión anónima no identifica dispositivos ni aplica cuotas. Los límites de
tráfico y consumo siguen pendientes antes de distribución amplia. No se autoriza
aplicar políticas de borrado al dataset para resolverlos.
