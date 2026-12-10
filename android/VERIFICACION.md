# Comprobación remota real · 27/11/2026

El usuario publicó/configuró el Worker desde el panel. Se ejecutó:

```sh
npm --prefix server run check:remote -- https://cr-ingest.sparkling-breeze-9a81.workers.dev
```

Resultado: salida 0. Sesión, subida JPEG real, renovación y reintento idéntico
respondieron 201; conflicto con otro JPEG en la misma clave respondió 409 y
credencial inválida en otra clave respondió 401. No se borraron objetos.

- Sesión: `08c61466-d07f-46b8-b437-c333a9038935`.
- Objeto confirmado por la API: `ingest/08c61466-d07f-46b8-b437-c333a9038935/1795815063714.jpg`.
- JPEG de prueba: 290 bytes; SHA-256 esperado:
  `74444d391fd8a5ec143c6c019162106c97109e36322dd4a8d0d1c080ec70b857`.
- Clave rechazada que debe estar ausente:
  `ingest/08c61466-d07f-46b8-b437-c333a9038935/1795815063715.jpg`.

La respuesta 201 confirma la escritura según el contrato del servidor. Falta
inspeccionar/descargar el objeto en el panel R2 para verificar bytes, hash y
legibilidad, y comprobar allí la ausencia de la clave rechazada. No se tiene
acceso directo al panel. Falta la prueba de captura/subida desde el teléfono.

Los apartados siguientes son el registro previo a esta comprobación; sus
referencias a falta de despliegue o de subida real describen ese estado anterior.

# Verificación local previa · API independiente cr-ingest · 27/11/2026

Se completó la implementación local del plan `CONTEXTO-SUBIDA-R2.md`. La app
conserva la versión 1.4 (código 5) y su URL predeterminada. No se modificaron el
otro repositorio del anotador ni recursos remotos.

- `npm --prefix server test`: **67 pruebas aprobadas**, sin fallos ni omitidas,
  Node 26.13.1. Regenera `server/dist/worker.js` con esbuild 0.28.2 fijado en
  `package.json` y `package-lock.json`.
- El mismo contrato se comprueba en Pages, Worker fuente y Worker compilado:
  sesión, renovación, firma inválida/caducada, aislamiento, validación JPEG,
  tamaño, configuración incompleta, fallos de R2 y métodos. Las rutas
  desconocidas del Worker responden 404.
- R2 simulado exige `If-None-Match: *` en toda escritura; comprueba una sola
  creación para peticiones concurrentes, 201 en reintentos idénticos, 409 con
  bytes distintos (también del mismo tamaño), preservación de bytes y metadatos,
  ausencia de prueba de igualdad y error de lectura. La simulación no acredita
  que el binding desplegado funcione: la prueba real sigue pendiente.
- El script remoto pasó contra el bundle con R2 simulado: inicio, subida JPEG,
  renovación, reintento, conflicto y credencial inválida, un solo objeto creado.
  Rechaza URL HTTP o con credenciales, query o ruta inesperada antes de la red.
  No se ejecutó contra Cloudflare.
- `JAVA_HOME=/opt/android-studio/jbr GRADLE_USER_HOME=/tmp/clash-gradle-home ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`:
  **BUILD SUCCESSFUL**, 49 tareas (48 al día), **10 pruebas JVM** conservadas
  sin fallos (cinco del detector y cinco del almacenamiento), Lint **0 errores
  y 7 avisos**. Se reutilizaron resultados al día: no hubo cambios Kotlin.
  El primer intento aislado falló por la comunicación local de Gradle; el
  comando aprobado fuera del aislamiento terminó correctamente.
- APK generado/validado: `app/build/outputs/apk/debug/app-debug.apk`.
- Bundle listo para editor: `server/dist/worker.js`, ESM sin imports externos.
  Instrucciones y comprobación remota: `server/README.md`.
- `server/ingest.patch` actualizado con la protección compartida; comprobación
  de aplicación e igualdad de los tres archivos en carpeta temporal aprobada.
  Su destino futuro son archivos ausentes; integrar manualmente si ya existen.

## Pendiente remoto y físico

El usuario debe crear/identificar el Worker nuevo `cr-ingest`, configurar su
binding al bucket existente y su secreto desde el panel, publicar el bundle y
confirmar la URL. No se han desplegado funciones ni cambiado objetos,
configuración de bucket, anotador, D1 u otros Workers.

Después se ejecutará `check:remote` con la URL real y se inspeccionarán en R2
el JPEG, su hash y la ausencia de la clave rechazada, conservando los objetos
válidos de prueba. Las pruebas locales no sustituyen esa comprobación.

Falta usar la URL real en Configuración avanzada del APK actual y realizar
captura física, legibilidad y cadencia, parada/revocación, rotación,
desconexión/reintento y renovación. No se probó el teléfono en esta continuación.
No consta ninguna subida real a R2 desde este entorno.

Los límites de tráfico y consumo requieren acuerdo antes de distribución amplia;
no se aplicaron cuotas ni políticas de borrado al dataset. AWS e inferencia
siguen fuera del alcance.

# Histórico · versión 1.2 con prueba local

Cambio solicitado: el público inicia captura sin introducir tokens. La URL de producción está configurada; el selector de URL queda en configuración avanzada. La app obtiene una credencial temporal automáticamente y la conserva solo en memoria. La clave de firma es configuración exclusiva del servidor.

- Gradle: `JAVA_HOME=/opt/android-studio/jbr GRADLE_USER_HOME=/tmp/clash-gradle-home ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` → **BUILD SUCCESSFUL**.
- Lint: **0 errores, 7 avisos**: dos de versiones fijadas (SDK objetivo y Gradle), cinco de textos del visor que actualmente están solo en español. Informe en `app/build/reports/lint-results-debug.html`.
- APK: `app/build/outputs/apk/debug/app-debug.apk`, versión 1.2, código 3, 881070 bytes.
- SHA-256: `69cc87a048ccbb20cb68958117b3939f9ef78c201f7ff1a3c47c5ad9a84b38af`.
- Pruebas locales JVM: **3 aprobadas**, sin errores ni omitidas. Comprueban bytes/timestamps originales, retención global de 30 JPEG entre sesiones y rechazo de rutas fuera del almacenamiento privado.
- La prueba local omite completamente la autorización de red y los envíos. Guarda los JPEG en almacenamiento privado y permite revisarlos con sus timestamps e intervalos al detener la sesión. No valida la subida a R2.

- Servidor: `node --test --test-isolation=none server/tests/ingest.test.mjs` → **16 pruebas aprobadas**. Cubre sesión anónima, renovación, integración sesión-subida, caducidad, firma alterada, rechazo de otra sesión, autenticación ausente, JPEG, límites de tamaño, clave estable al reintentar, configuración y fallo R2. R2 simulado.
- El parche actualizado añade tres archivos a un checkout sin la versión anterior y pasa `git apply --check`. Las funciones se actualizaron también en el repositorio local del anotador. No se ha publicado ni configurado Cloudflare remoto.
- Instalación física de 1.2: `adb install -r app/build/outputs/apk/debug/app-debug.apk` devolvió **Success** en el Xiaomi conectado. Se abrió la actividad principal con `adb shell am start -n dev.eddux.clashcapture/.MainActivity`. No se autorizó ni ejecutó una sesión de MediaProjection durante esta comprobación.
- El nuevo contrato sustituye el token compartido del prototipo por autorización temporal automática. Se documenta completo en README.md.

## Pendiente

Configurar `INGEST_SIGNING_KEY`, binding `CR_VIDEOS`, límites de tráfico de las rutas públicas y desplegar Pages. La emisión es anónima: las credenciales temporales no son identidad de usuario/dispositivo ni cuotas de consumo. No se realizó ninguna subida real a R2.

Completar las pruebas de aceptación de README.md con teléfono y backend desplegado: autorización Android, JPEG legibles de Clash Royale, timestamps aproximadamente cada 1000 ms, parada/revocación, rotación, desconexión/reconexión y renovación de sesión. La prueba de compilación y el servidor simulado no sustituyen esas comprobaciones.

Para la prueba inmediata en teléfono: Probar captura sin conexión → autorizar Clash Royale → jugar 10–15 s → Detener → Ver capturas locales. No se confirmó aún una captura real del juego ni su legibilidad: requiere la autorización y la acción del usuario en el teléfono. El backend no interviene en esta prueba.
