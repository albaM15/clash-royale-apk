package dev.eddux.clashcapture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class CaptureService : Service() {
    private val running = AtomicBoolean(false)
    private val recording = AtomicBoolean(false)
    private val inFlight = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val captureThread = HandlerThread("AssistantCapture")
    private lateinit var capture: Handler
    private val network = Executors.newSingleThreadExecutor()
    private val ringBuffer = FrameRingBuffer(7)

    private var speaker: RecommendationSpeaker? = null
    private var overlay: FloatingOverlayController? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var latest: Image? = null
    private var hasFrame = false
    private var dirty = false
    private var cachedFrameB64: String? = null
    private var width = 0
    private var height = 0
    private var nextTick = 0L
    private var lastAutoWarmupElapsedMs = 0L

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            finish("Android cerró la captura de pantalla")
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (running.get()) {
                runCatching { resize(width, height) }
                    .onFailure { finish("No se pudo adaptar la captura al tamaño de pantalla") }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        captureThread.start()
        capture = Handler(captureThread.looper)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("capture", "Asistente Clash Royale", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            finish("Asistente detenido")
            return START_NOT_STICKY
        }
        if (running.get()) return START_NOT_STICKY

        @Suppress("DEPRECATION")
        val permission = intent?.getParcelableExtra<Intent>("permission")
        if (permission == null) {
            finish("Falta permiso de captura; vuelve a activar el asistente")
            return START_NOT_STICKY
        }

        try {
            val stopIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, CaptureService::class.java).setAction("STOP"),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val openIntent = PendingIntent.getActivity(
                this,
                2,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, "capture")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Asistente Clash activo")
                .setContentText("Usa la pelotita flotante para iniciar o pausar")
                .setContentIntent(openIntent)
                .setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Detener", stopIntent).build())
                .build()

            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(1, notification)
            }

            running.set(true)
            recording.set(false)
            ringBuffer.clear()

            speaker = RecommendationSpeaker(this)
            overlay = FloatingOverlayController(
                context = this,
                onToggleRecording = ::toggleRecording,
                onToggleMute = ::toggleMute,
                onCloseRequested = { finish("Asistente detenido desde la burbuja") },
            ).also { ctrl ->
                ctrl.show()
                ctrl.updateState(recording = false, awsState = Session.status.awsState, muted = false)
            }

            Session.update {
                it.copy(
                    serviceActive = true,
                    recording = false,
                    muted = false,
                    message = "Burbuja lista · pulsa ▶ para iniciar partida",
                )
            }

            projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(intent.getIntExtra("result", Activity.RESULT_OK), permission)
            projection!!.registerCallback(callback, capture)

            startCapture()
        } catch (_: Exception) {
            finish("No se pudo iniciar el asistente flotante")
        }
        return START_NOT_STICKY
    }

    private fun toggleRecording() {
        val next = !recording.get()
        recording.set(next)
        if (!next) {
            ringBuffer.clear()
            speaker?.stopSpeaking()
        }
        val msg = if (next) "Capturando partida (llenando 4 frames...)" else "Pausado · pulsa ▶ al iniciar partida"
        Session.update { it.copy(recording = next, message = msg) }
        val s = Session.status
        overlay?.updateState(recording = next, awsState = s.awsState, muted = s.muted)
        if (next) {
            overlay?.showRecommendation("Capturando partida...")
        }
    }

    private fun toggleMute() {
        val currentSpeaker = speaker ?: return
        val nextMuted = !currentSpeaker.muted
        currentSpeaker.muted = nextMuted
        if (nextMuted) {
            currentSpeaker.stopSpeaking()
        }
        Session.update { it.copy(muted = nextMuted) }
        val s = Session.status
        overlay?.updateState(recording = s.recording, awsState = s.awsState, muted = nextMuted)
    }

    private fun startCapture() {
        capture.post {
            if (!running.get()) return@post
            try {
                val size = screenSize()
                resize(size.first, size.second)
                display = projection!!.createVirtualDisplay(
                    "ClashAssistant",
                    width,
                    height,
                    resources.configuration.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader!!.surface,
                    null,
                    capture,
                )
                nextTick = SystemClock.uptimeMillis() + 1000
                capture.postAtTime(tick, nextTick)
            } catch (_: Exception) {
                finish("No se pudo iniciar la captura de pantalla")
            }
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun resize(sourceWidth: Int, sourceHeight: Int) {
        if (sourceWidth <= 0 || sourceHeight <= 0) return
        val scale = minOf(1.0, 512.0 / maxOf(sourceWidth, sourceHeight))
        val w = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
        val h = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
        if (reader != null && w == width && h == height) return

        val replacement = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        replacement.setOnImageAvailableListener({ source ->
            if (running.get() && source === reader) {
                try {
                    source.acquireLatestImage()?.let { image ->
                        latest?.close()
                        latest = image
                        dirty = true
                    }
                } catch (_: IllegalStateException) {
                    // Surface closed or resized mid-frame.
                }
            }
        }, capture)

        display?.surface = null
        latest?.close()
        latest = null
        reader?.close()
        cachedFrameB64 = null
        hasFrame = false
        dirty = false
        width = w
        height = h
        reader = replacement
        display?.resize(w, h, resources.configuration.densityDpi)
        display?.surface = replacement.surface
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 34) {
            capture.post {
                if (running.get()) {
                    val size = screenSize()
                    runCatching { resize(size.first, size.second) }
                        .onFailure { finish("No se pudo adaptar la captura a la rotación") }
                }
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running.get()) return
            val timestamp = System.currentTimeMillis()
            try {
                if (dirty && latest != null) {
                    cachedFrameB64 = encodeBase64(latest!!)
                    hasFrame = true
                    dirty = false
                }
                val frameB64 = cachedFrameB64
                if (recording.get() && hasFrame && frameB64 != null) {
                    ringBuffer.push(timestamp, frameB64)
                    val window = ringBuffer.snapshotFourFrames()
                    if (window != null) {
                        dispatchInference(window.first, window.second)
                    } else {
                        val buffered = ringBuffer.size()
                        main.post {
                            if (recording.get()) {
                                overlay?.showRecommendation("Preparando ventana ($buffered/4)...")
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                Session.update { it.copy(errors = it.errors + 1, message = "Error al capturar frame") }
            }
            nextTick += 1000
            if (nextTick <= SystemClock.uptimeMillis()) {
                nextTick = SystemClock.uptimeMillis() + 1000
            }
            capture.postAtTime(this, nextTick)
        }
    }

    private fun encodeBase64(image: Image): String {
        val plane = image.planes[0]
        check(plane.pixelStride == 4)
        val packed = ByteBuffer.allocate(image.width * image.height * 4)
        val row = ByteArray(image.width * 4)
        val buffer = plane.buffer
        for (y in 0 until image.height) {
            buffer.position(y * plane.rowStride)
            buffer.get(row)
            packed.put(row)
        }
        packed.rewind()
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.copyPixelsFromBuffer(packed)
            val jpegBytes = ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 75, out))
                out.toByteArray()
            }
            return Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        } finally {
            bitmap.recycle()
        }
    }

    private fun dispatchInference(timestampMs: Long, frames: List<String>) {
        if (!inFlight.compareAndSet(false, true)) return
        val baseUrl = Session.config.baseUrl
        network.submit {
            try {
                if (!running.get() || !recording.get()) return@submit
                val result = AwsInferenceClient.predict(baseUrl, frames, timestampMs)
                if (!running.get() || !recording.get()) return@submit

                when (result.httpCode) {
                    200 -> {
                        val msLabel = result.inferenceMs?.let { "${it.roundToInt()} ms" } ?: "ok"
                        val pillText = "${result.recommendation} · $msLabel"
                        Session.update {
                            it.copy(
                                awsState = "ready",
                                lastRecommendation = result.recommendation,
                                lastInferenceMs = result.inferenceMs,
                                requestsSent = it.requestsSent + 1,
                                message = "Inferencia activa ($msLabel)",
                            )
                        }
                        main.post {
                            if (recording.get()) {
                                overlay?.updateState(recording = true, awsState = "ready", muted = Session.status.muted)
                                overlay?.showRecommendation(pillText)
                                speaker?.speak(result.recommendation)
                            }
                        }
                    }
                    503 -> {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastAutoWarmupElapsedMs > 30_000L) {
                            lastAutoWarmupElapsedMs = now
                            runCatching { AwsInferenceClient.triggerWarmup(baseUrl) }
                        }
                        Session.update {
                            it.copy(
                                awsState = "warming_up",
                                message = "AWS despertando GPU...",
                            )
                        }
                        main.post {
                            if (recording.get()) {
                                overlay?.updateState(recording = true, awsState = "warming_up", muted = Session.status.muted)
                                overlay?.showRecommendation("AWS despertando...")
                            }
                        }
                    }
                    else -> {
                        Session.update {
                            it.copy(
                                errors = it.errors + 1,
                                message = "Error HTTP ${result.httpCode} en /predict",
                            )
                        }
                        main.post {
                            if (recording.get()) {
                                overlay?.showRecommendation("Error HTTP ${result.httpCode}")
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                if (running.get()) {
                    Session.update {
                        it.copy(errors = it.errors + 1, message = "Sin conexión con AWS")
                    }
                    main.post {
                        if (recording.get()) {
                            overlay?.showRecommendation("Sin conexión con AWS")
                        }
                    }
                }
            } finally {
                inFlight.set(false)
            }
        }
    }

    private fun finish(message: String) {
        main.post {
            Session.resetServiceState(message)
            stopSelf()
        }
    }

    override fun onDestroy() {
        running.set(false)
        recording.set(false)
        ringBuffer.clear()
        overlay?.dismiss()
        overlay = null
        speaker?.shutdown()
        speaker = null
        network.shutdownNow()
        capture.removeCallbacksAndMessages(null)
        capture.post {
            latest?.close()
            latest = null
            display?.release()
            display = null
            reader?.close()
            reader = null
            cachedFrameB64 = null
            hasFrame = false
            projection?.unregisterCallback(callback)
            projection?.stop()
            projection = null
            captureThread.quitSafely()
        }
        Session.resetServiceState(Session.status.message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null
}
