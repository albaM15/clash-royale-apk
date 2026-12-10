# Contexto y plan aceptado: subida independiente a R2

Fecha: 27 de noviembre de 2026.

## Propósito de este documento

Conservar el contexto de la conversación antes de empezar a implementar la API
independiente de subida. El usuario aceptó el plan y pidió crear primero este
Markdown. Este documento registra decisiones y pendientes; no acredita un
despliegue ni una subida real.

## Objetivo y alcance acordados

Habilitar el recorrido **app Android → Worker independiente → bucket existente
`cr-videos`**, con imágenes bajo `ingest/<sesión>/<timestamp>.jpg`.

El usuario quiere resolver la subida real a R2 y dejar el anotador para después.
Se acordó usar un Worker nuevo llamado `cr-ingest`, con las mismas rutas y el
mismo contrato que ya entiende la app. AWS, inferencia y modelo siguen fuera de
alcance.

La raíz de Gradle y de este trabajo es `android/`. Deben respetarse `AGENTS.md`,
la interfaz en español y el requisito actualizado de uso público sin introducir
tokens. El contexto original del prototipo con token manual no prevalece sobre
ese requisito.

## Restricción prioritaria: proteger el dataset

El usuario expresó explícitamente que no se debe borrar nada ni modificar nada
ajeno a lo solicitado, por el riesgo de perder su dataset. Se acordó:

- No borrar ni sobrescribir objetos existentes de R2.
- No ejecutar limpiezas, borrados masivos ni comandos destructivos.
- No crear, borrar o recrear el bucket `cr-videos`.
- No cambiar permisos, acceso público, políticas de retención, ciclo de vida ni
  configuración del bucket.
- No modificar el anotador, D1, otros Workers ni otros recursos de Cloudflare.
- Limitar los cambios del repositorio a la API independiente, compilación de esa
  API, pruebas y documentación necesarias para este trabajo.
- Vincular únicamente el Worker nuevo con el bucket existente.
- Subir las pruebas y capturas bajo sesiones nuevas generadas por el servidor,
  exclusivamente en el prefijo `ingest/`.
- Conservar los objetos válidos de prueba; no borrarlos automáticamente.

La implementación debe añadir una **escritura condicional atómica en R2** para
rechazar la creación si la clave ya existe. No basta con comprobar previamente
la existencia y escribir después, porque permitiría una carrera. Antes de
publicar debe verificarse la condición adecuada en la documentación vigente de
R2 y probarse que protege el objeto original.

Los reintentos deben conservar sesión y timestamp. Si la clave ya existe, la
API solo podrá confirmar un reintento como correcto si puede verificar que
corresponde a los mismos bytes; si no puede demostrarlo, devolverá un conflicto
sin escribir. Hay que concretar y documentar ese comportamiento al implementar,
manteniendo compatible la confirmación de subidas de la app. La protección del
objeto existente tiene prioridad.

Si ya existe un Worker llamado `cr-ingest`, no sustituir su código sin comprobar
primero su contenido y pertenencia a esta entrega. Una coincidencia de nombre
no autoriza a modificar un recurso ajeno.

## Estado comprobado del repositorio

En la revisión de esta conversación:

- Rama `dev`, commit `2dd22d6`, merge del PR #1 de `feature/filtro-partida`.
- App Kotlin, paquete `dev.eddux.clashcapture`, versión **1.4**, código **5**.
- AGP 9.1.1, Gradle 9.3.1, mínimo API 26, compile SDK 37, target SDK 36.
- No había cambios locales sin confirmar antes de crear este documento.

Las novedades integradas fueron:

1. **Versión 1.3, `24d82a6`:** filtro `GameplayDetector` antes de comprimir y
   guardar o subir; contador «Fuera de partida».
2. **Versión 1.4, `9376ebf`:** el modo local conserva las capturas de partida de
   la sesión actual, sustituye la retención anterior de 30 imágenes y aplica un
   tope de seguridad de 1200.

Se detectaron referencias antiguas en la documentación: el README raíz habla de
30 imágenes; el README de Android indica versión 1.2 y tres pruebas JVM;
`VERIFICACION.md` conserva resultados históricos de la 1.2. No interpretar esas
referencias como el estado actual del código.

## Flujo actual de Android

1. El usuario elige subir o probar captura sin conexión.
2. Android solicita consentimiento MediaProjection en cada sesión.
3. Un servicio en primer plano permite detener desde la notificación.
4. En modo de subida, se obtiene autorización del servidor antes de capturar.
5. Cada 1000 ms se procesa la imagen más reciente con reloj monotónico.
6. `GameplayDetector` reduce a 216 píxeles de ancho y busca una fila con al menos
   ocho píxeles magenta en el 15 % inferior. Es una heurística de barra/gota de
   elixir; no una garantía de reconocimiento universal.
7. Solo las imágenes aceptadas se comprimen a JPEG, calidad 85 y lado mayor
   máximo de 1280 píxeles, conservando proporción.
8. La subida funciona en otro hilo: ocho imágenes en cola y una en envío, hasta
   tres intentos, conservando sesión y timestamp.
9. Detener o revocar libera recursos y cancela lo pendiente. La cola de subida
   no persiste para enviarse después.

Una sesión puede contener varias partidas. El modo local funciona sin red,
permite revisar las imágenes después de detener y elimina las sesiones locales
anteriores al iniciar otra prueba, conforme al comportamiento ya existente.
Ese comportamiento del teléfono es distinto del dataset de R2; este trabajo no
autoriza nuevos borrados en ninguno de los dos.

## Contrato actual que se reutilizará

Las funciones existentes están en `server/annotator/functions/`:

- `_ingest-auth.js`: emisión y verificación HMAC-SHA256.
- `api/ingest-session.js`: creación y renovación anónimas.
- `api/ingest.js`: validación del JPEG y escritura en R2.

### Autorización temporal

`POST /api/ingest-session` sin credencial devuelve `201` con `sessionId`,
`token`, `expiresAt` y `expiresIn` (3600 segundos). El servidor elige la sesión.
La misma ruta con una credencial vigente renueva la misma sesión. Las
credenciales temporales de Android viven solo en memoria.

### Envío de imágenes

`POST /api/ingest` recibe bytes JPEG y estos encabezados:

```text
Content-Type: image/jpeg
Authorization: Bearer <credencial temporal>
X-Session-Id: <sesión>
X-Capture-Timestamp: <hora original en milisegundos>
```

Valida firma, caducidad, pertenencia a la sesión, identificador, timestamp,
estructura JPEG y máximo de 2 MiB. La clave es
`ingest/<sesión>/<timestamp>.jpg`. Una subida correcta responde `201` con `key`.

La protección contra sobrescrituras descrita arriba es un requisito adicional
acordado después del plan inicial. El código actual todavía no la implementa.
Si requiere ajustar la función compartida, el cambio se limitará a esa
protección y sus pruebas; no se desplegará el anotador.

## Acceso a Cloudflare y responsabilidades

El usuario entra con su propia identidad, invitada a la cuenta de su compañero,
donde están el proyecto y el bucket. Indicó que puede crear Workers desde el
panel. No se ha comprobado todavía que pueda configurar bindings o secretos.

Se acordó continuar mediante el **panel del navegador**. En esta sesión no se
encontró una sesión de Cloudflare configurada en el ordenador ni una herramienta
para manejar el navegador del usuario. Por tanto:

- El agente preparará código, archivo desplegable, pruebas e instrucciones.
- El usuario realizará los pasos del panel y comunicará nombre y URL pública.
- No se pedirán contraseñas ni tokens por el chat.
- No es necesario localizar una opción llamada «API access» para seguir con el
  panel. Esa opción causó confusión en la conversación y se descartó como paso
  previo.
- Si más adelante se cambia a Wrangler con permisos granulares, habrá que
  configurar por separado una credencial limitada localmente. No asumir que
  `wrangler login` resuelve ese caso: la documentación consultada indica que el
  flujo OAuth no admite actualmente esa autorización granular.

## Plan aceptado, en orden de ejecución

### 1. Crear este documento antes de implementar

Conservar contexto, decisiones, restricciones y pruebas pendientes para que el
trabajo pueda continuarse sin perder los acuerdos.

### 2. Preparar la API independiente

Crear una entrada en `server/worker/` que adapte las funciones compartidas al
manejador `fetch` de Workers y dirija las dos rutas existentes. Las rutas
desconocidas devolverán `404`; se conservarán los rechazos por método y las
validaciones del contrato.

Añadir la protección atómica contra sobrescrituras y el tratamiento seguro de
reintentos antes de cualquier prueba remota de escritura.

### 3. Generar un archivo para el editor de Cloudflare

Añadir `esbuild` como dependencia de desarrollo con versión fijada y archivo de
bloqueo, y un comando que genere un único `worker.js` con sus módulos incluidos.
Sirve para pegar el resultado en «Edit code» sin necesitar Wrangler. El archivo
generado no contendrá secretos; esbuild no se ejecutará en el APK.

La descarga anterior se interrumpió durante la solicitud de aprobación. El
repositorio seguía limpio y `server/package.json` no había cambiado al preparar
este documento. Verificar el estado antes de reanudar la instalación.

### 4. Verificar localmente

Ejecutar las pruebas existentes y añadir cobertura del adaptador y del archivo
compilado. Comprobar el contrato en ambas entradas para evitar divergencias.
Probar expresamente duplicados, conflictos y conservación de objetos originales.

Preparar un script de comprobación remota que reciba la URL publicada, obtenga
una sesión y suba el JPEG real de prueba. No imprimirá credenciales.

### 5. Configurar el Worker desde el panel

El usuario creará o identificará el Worker nuevo `cr-ingest`, en la cuenta que
contiene el bucket. Configurará únicamente en ese Worker:

```text
Binding R2: CR_VIDEOS → cr-videos
Secret: INGEST_SIGNING_KEY
```

La clave será aleatoria, de 32 bytes, generada localmente e introducida
directamente como secreto en Cloudflare. El agente preparará el comando; el
valor no se guardará en el repositorio, el APK ni los registros.

Publicar el archivo preparado y usar inicialmente la URL HTTPS de
`workers.dev`, sin configurar un dominio propio.

### 6. Comprobar la subida real desde el ordenador

Solicitar una sesión nueva y subir el JPEG de prueba. Confirmar respuesta,
clave y conservación de bytes al abrir el objeto en el panel de R2. Verificar
rechazo de una credencial inválida sin crear objetos. Mantener los objetos
válidos de prueba identificados por su sesión; no limpiarlos automáticamente.

### 7. Probar desde Android

Configurar en «Configuración avanzada» la URL real terminada en `/api/ingest`.
La app ya deduce `/api/ingest-session` en ese mismo servidor.

Usar inicialmente el APK actual. No cambiar la URL predeterminada del APK ni
distribuir una versión nueva en esta primera fase; esa promoción queda para
después de verificar la subida.

El usuario autorizará Android, abrirá Clash Royale y jugará entre 15 y 30
segundos. Comprobar contadores, JPEG en R2, cadencia cercana a un segundo durante
partida, parada desde la notificación, revocación, rotación y comportamiento
ante desconexión breve. La falta de red puede causar descartes según la cola
actual; no se promete recuperación de todas las imágenes.

### 8. Documentar resultados y pendientes

Actualizar documentación dentro de `android/` y distinguir pruebas locales,
simuladas, remotas y físicas. No presentar como realizado lo que necesite aún
acceso al panel o intervención en el teléfono.

## Verificaciones ya ejecutadas en esta conversación

```sh
JAVA_HOME=/opt/android-studio/jbr GRADLE_USER_HOME=/tmp/clash-gradle-home ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
node --test --test-isolation=none server/tests/ingest.test.mjs
```

Resultados de la revisión anterior a este documento:

- Gradle: **BUILD SUCCESSFUL**.
- JVM: **10 pruebas aprobadas**, cinco del detector y cinco del almacenamiento.
- Lint: **0 errores y 7 avisos**.
- Servidor: **16 pruebas aprobadas**, con R2 simulado.
- APK generado: `app/build/outputs/apk/debug/app-debug.apk`.

Estas verificaciones corresponden al código previo a la API independiente.
Todavía no prueban la escritura condicional ni una subida real a R2.

## Criterios de aceptación y límites

La entrega se considerará verificada cuando una sesión del teléfono produzca
JPEG legibles de la partida en `cr-videos/ingest/<sesión>/`, relacionados con las
subidas confirmadas y timestamps originales, y los objetos preexistentes se
conserven sin cambios.

Las pruebas deben incluir sesiones y renovación, firma alterada o caducada,
aislamiento entre sesiones, JPEG inválido o excesivo, configuración incompleta,
error de R2, reintento del mismo JPEG y conflicto con bytes distintos sin
sobrescribir el original.

No consta una subida real a R2 ni una prueba física completa de esta entrega.
Tampoco se ha publicado o configurado Cloudflare durante esta conversación.
Nombre y URL definitivos del Worker siguen pendientes de confirmar en el panel.

Antes de distribuir a gran escala seguirá pendiente acordar límites de tráfico
y consumo/retención. La emisión anónima no acredita identidad ni implementa
cuotas por usuario. Este trabajo no autoriza aplicar políticas de borrado al
dataset para resolver ese pendiente.
