package dev.eddux.clashcapture

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var statusDot: View
    private lateinit var awsStatusLabel: TextView
    private lateinit var wakeBtn: LinearLayout
    private lateinit var heroBtn: Button
    private lateinit var footerText: TextView

    private var awaitingConsent = false
    private var pollingWarmup = false

    private val uiRefresh = object : Runnable {
        override fun run() {
            val s = Session.status
            renderAwsState(s)

            if (s.serviceActive) {
                heroBtn.setText(R.string.stop_assistant)
                heroBtn.setBackgroundResource(R.drawable.btn_battle_red)
                heroBtn.setTextColor(Color.WHITE)
            } else {
                heroBtn.setText(R.string.start_assistant)
                heroBtn.setBackgroundResource(R.drawable.btn_battle_gold)
                heroBtn.setTextColor(Color.rgb(34, 19, 0))
            }
            heroBtn.isEnabled = !awaitingConsent

            footerText.text = when {
                s.requestsSent > 0 -> {
                    val ms = s.lastInferenceMs?.let { "${it.roundToInt()} ms" } ?: "—"
                    "Última jugada: ${s.lastRecommendation} ($ms)"
                }
                s.serviceActive -> "Burbuja activa · toca ▶ al empezar la partida"
                else -> s.message
            }

            handler.postDelayed(this, 500)
        }
    }

    private val warmupPoll = object : Runnable {
        override fun run() {
            if (!pollingWarmup) return
            refreshAwsStatus(continuePolling = true)
            handler.postDelayed(this, 5000)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics,
    ).toInt()

    private fun displayTypeface(): Typeface = runCatching {
        resources.getFont(R.font.clash_display)
    }.getOrDefault(Typeface.DEFAULT_BOLD)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        awaitingConsent = savedInstanceState?.getBoolean("consent") ?: false
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val initialUrl = prefs.getString("aws_url", AwsInferenceClient.DEFAULT_BASE_URL)
            ?.takeIf { AwsInferenceClient.validBaseUrl(it) }
            ?: AwsInferenceClient.DEFAULT_BASE_URL
        Session.config = AwsConfig(initialUrl)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_arena)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val hPad = dp(24)
        val vPad = dp(20)
        root.setPadding(hPad, vPad, hPad, vPad)
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                view.setPadding(hPad + bars.left, vPad + bars.top, hPad + bars.right, vPad + bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    hPad + insets.systemWindowInsetLeft,
                    vPad + insets.systemWindowInsetTop,
                    hPad + insets.systemWindowInsetRight,
                    vPad + insets.systemWindowInsetBottom,
                )
            }
            insets
        }

        // Top bar: discreet arena badge + settings gear icon
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val envBadge = TextView(this).apply {
            text = "ARENA AI"
            setTextColor(Color.rgb(147, 180, 232))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(120, 22, 41, 82))
                setStroke(dp(1), Color.rgb(43, 74, 138))
            }
        }
        val settingsBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings)
            contentDescription = getString(R.string.settings_desc)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(120, 22, 41, 82))
                setStroke(dp(1), Color.rgb(43, 74, 138))
            }
            setOnClickListener { openSettingsDialog() }
        }
        topBar.addView(envBadge)
        topBar.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(topBar)

        root.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))

        // Center Hero: crest + game display title + 1-line subtitle
        val crest = ImageView(this).apply {
            setImageResource(R.drawable.hero_crest)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(
            crest,
            LinearLayout.LayoutParams(dp(148), dp(148)).apply { bottomMargin = dp(16) },
        )

        val title = TextView(this).apply {
            text = "CLASH COACH"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = displayTypeface()
            letterSpacing = 0.03f
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 4f, Color.rgb(5, 10, 24))
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "Recomendaciones IA en tiempo real"
            setTextColor(Color.rgb(147, 180, 232))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }
        root.addView(
            subtitle,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) },
        )

        root.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))

        // Compact AWS status strip with contextual "DESPERTAR" elixir chip
        val statusStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_panel)
            setPadding(dp(16), dp(14), dp(14), dp(14))
        }
        statusDot = View(this).apply {
            background = dotDrawable(Color.rgb(100, 116, 139))
        }
        awsStatusLabel = TextView(this).apply {
            text = "Consultando servidor AWS..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
        }
        wakeBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.btn_elixir_chip)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
            setOnClickListener { triggerWarmup() }

            val bolt = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_bolt)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            val wakeLabel = TextView(this@MainActivity).apply {
                setText(R.string.wake_aws)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.04f
            }
            addView(bolt, LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(4) })
            addView(wakeLabel)
        }

        statusStrip.addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
        statusStrip.addView(awsStatusLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusStrip.addView(wakeBtn)
        root.addView(
            statusStrip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(16) },
        )

        // Single 3D Battle Hero Button
        heroBtn = Button(this).apply {
            setText(R.string.start_assistant)
            setBackgroundResource(R.drawable.btn_battle_gold)
            setTextColor(Color.rgb(34, 19, 0))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = displayTypeface()
            letterSpacing = 0.04f
            isAllCaps = true
            setOnClickListener {
                if (Session.status.serviceActive) {
                    stopService(Intent(this@MainActivity, CaptureService::class.java))
                } else {
                    beginFloatingAssistant()
                }
            }
        }
        root.addView(
            heroBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(62)).apply {
                bottomMargin = dp(14)
            },
        )

        footerText = TextView(this).apply {
            text = "Listo para activar el asistente"
            setTextColor(Color.rgb(140, 168, 217))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            maxLines = 2
        }
        root.addView(footerText)

        setContentView(root)
    }

    private fun dotDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun renderAwsState(s: Session.Status) {
        val (dotColor, text, showWake) = when (s.awsState) {
            "ready" -> Triple(Color.rgb(34, 197, 94), "GPU lista para jugar", false)
            "warming_up" -> Triple(Color.rgb(245, 158, 11), "Despertando GPU (2-5 min)...", false)
            "sleeping" -> Triple(Color.rgb(217, 70, 239), "GPU dormida (\$0/h)", true)
            "error" -> Triple(Color.rgb(239, 68, 68), "Sin respuesta de AWS", false)
            else -> Triple(Color.rgb(100, 116, 139), "Consultando servidor AWS...", false)
        }
        statusDot.background = dotDrawable(dotColor)
        awsStatusLabel.text = text
        wakeBtn.visibility = if (showWake) View.VISIBLE else View.GONE
    }

    private fun openSettingsDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(Session.config.baseUrl)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(147, 180, 232))
            hint = "https://..."
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(input)
        }

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Endpoint AWS API Gateway")
            .setView(container)
            .setPositiveButton("Guardar") { _, _ ->
                val candidate = AwsInferenceClient.normalizeBaseUrl(input.text.toString())
                if (!AwsInferenceClient.validBaseUrl(candidate)) {
                    Toast.makeText(this, "Ingresa una URL HTTPS válida.", Toast.LENGTH_LONG).show()
                } else {
                    getSharedPreferences("settings", MODE_PRIVATE).edit().putString("aws_url", candidate).apply()
                    Session.config = AwsConfig(candidate)
                    refreshAwsStatus(continuePolling = false)
                }
            }
            .setNeutralButton("Restaurar") { _, _ ->
                val def = AwsInferenceClient.DEFAULT_BASE_URL
                getSharedPreferences("settings", MODE_PRIVATE).edit().putString("aws_url", def).apply()
                Session.config = AwsConfig(def)
                refreshAwsStatus(continuePolling = false)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun refreshAwsStatus(continuePolling: Boolean) {
        val baseUrl = Session.config.baseUrl
        executor.submit {
            runCatching { AwsInferenceClient.fetchStatus(baseUrl) }
                .onSuccess { res ->
                    Session.update {
                        it.copy(
                            awsState = res.status,
                            currentCopies = res.currentCopies,
                            desiredCopies = res.desiredCopies,
                        )
                    }
                    if (continuePolling && (res.status == "ready" || res.status == "error")) {
                        pollingWarmup = false
                        handler.removeCallbacks(warmupPoll)
                    }
                }
                .onFailure {
                    Session.update { it.copy(awsState = "error") }
                }
        }
    }

    private fun triggerWarmup() {
        val baseUrl = Session.config.baseUrl
        wakeBtn.isEnabled = false
        Session.update { it.copy(awsState = "warming_up", message = "Enviando señal de encendido...") }
        executor.submit {
            runCatching { AwsInferenceClient.triggerWarmup(baseUrl) }
                .onSuccess { res ->
                    Session.update {
                        it.copy(
                            awsState = res.status,
                            currentCopies = res.currentCopies,
                            desiredCopies = res.desiredCopies,
                            message = if (res.status == "ready") "GPU lista" else "Calentando GPU en AWS...",
                        )
                    }
                    handler.post {
                        wakeBtn.isEnabled = true
                        if (res.status != "ready") {
                            pollingWarmup = true
                            handler.removeCallbacks(warmupPoll)
                            handler.postDelayed(warmupPoll, 5000)
                        }
                    }
                }
                .onFailure {
                    handler.post { wakeBtn.isEnabled = true }
                    Session.update { it.copy(awsState = "error", message = "No se pudo despertar AWS") }
                }
        }
    }

    private fun beginFloatingAssistant() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Activa \"Mostrar sobre otras aplicaciones\" para la burbuja flotante.",
                Toast.LENGTH_LONG,
            ).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                )
            )
            return
        }

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("notificationAsked", false)
        ) {
            prefs.edit().putBoolean("notificationAsked", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
            return
        }

        awaitingConsent = true
        heroBtn.isEnabled = false
        val mgr = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mgr.createScreenCaptureIntent(), 10)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        results: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 11) {
            Toast.makeText(this, "Toca de nuevo \"ACTIVAR ASISTENTE\".", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("API de Activity compatible con Android 8+")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 10) return
        awaitingConsent = false
        if (resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, CaptureService::class.java).apply {
                    putExtra("permission", data)
                    putExtra("result", resultCode)
                }
            )
            moveTaskToBack(true)
        } else {
            Session.update { it.copy(message = "Permiso de captura cancelado") }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("consent", awaitingConsent)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        refreshAwsStatus(continuePolling = pollingWarmup)
        handler.post(uiRefresh)
    }

    override fun onPause() {
        handler.removeCallbacks(uiRefresh)
        super.onPause()
    }

    override fun onDestroy() {
        pollingWarmup = false
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        super.onDestroy()
    }
}
