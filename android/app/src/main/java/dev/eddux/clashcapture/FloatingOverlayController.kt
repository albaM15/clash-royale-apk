package dev.eddux.clashcapture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class FloatingOverlayController(
    private val context: Context,
    private val onToggleRecording: () -> Unit,
    private val onToggleMute: () -> Unit,
    private val onCloseRequested: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var pillView: TextView? = null
    private var dockView: LinearLayout? = null
    private var toggleBtn: ImageView? = null
    private var muteBtn: ImageView? = null
    private var dockParams: WindowManager.LayoutParams? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
    ).toInt()

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun circleBg(color: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(2), strokeColor)
        }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (dockView != null) return

        val pill = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(9), dp(18), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.argb(232, 13, 27, 62))
                setStroke(dp(2), Color.rgb(245, 158, 11))
            }
            visibility = View.GONE
        }

        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        val mainBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_play)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = circleBg(Color.rgb(30, 58, 138), Color.rgb(255, 210, 51))
            contentDescription = "Iniciar o pausar partida"
        }

        val mute = ImageView(context).apply {
            setImageResource(R.drawable.ic_volume_on)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = circleBg(Color.argb(225, 19, 38, 84), Color.rgb(59, 102, 184))
            contentDescription = "Silenciar voz"
            setOnClickListener { onToggleMute() }
        }

        val close = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = circleBg(Color.argb(225, 19, 38, 84), Color.rgb(59, 102, 184))
            contentDescription = "Cerrar asistente"
            setOnClickListener { onCloseRequested() }
        }

        val dock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(mainBtn, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(mute, LinearLayout.LayoutParams(dp(36), dp(36)).apply { topMargin = dp(8) })
            addView(close, LinearLayout.LayoutParams(dp(36), dp(36)).apply { topMargin = dp(6) })
        }

        val dParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val metrics = context.resources.displayMetrics
            x = (metrics.widthPixels - dp(72)).coerceAtLeast(0)
            y = (metrics.heightPixels / 3).coerceAtLeast(dp(80))
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var dragged = false

        mainBtn.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = dParams.x
                    startY = dParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        dragged = true
                    }
                    if (dragged) {
                        dParams.x = startX + dx
                        dParams.y = startY + dy
                        runCatching { windowManager.updateViewLayout(dock, dParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        onToggleRecording()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(pill, pillParams)
        windowManager.addView(dock, dParams)
        pillView = pill
        dockView = dock
        toggleBtn = mainBtn
        muteBtn = mute
        dockParams = dParams
    }

    fun updateState(recording: Boolean, awsState: String, muted: Boolean) {
        val btn = toggleBtn ?: return
        when {
            !recording -> {
                btn.setImageResource(R.drawable.ic_play)
                btn.background = circleBg(Color.rgb(30, 58, 138), Color.rgb(255, 210, 51))
                pillView?.visibility = View.GONE
            }
            awsState == "warming_up" -> {
                btn.setImageResource(R.drawable.ic_bolt)
                btn.background = circleBg(Color.rgb(217, 119, 6), Color.rgb(253, 230, 138))
            }
            else -> {
                btn.setImageResource(R.drawable.ic_stop)
                btn.background = circleBg(Color.rgb(220, 38, 38), Color.rgb(252, 165, 165))
            }
        }
        muteBtn?.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
    }

    fun showRecommendation(text: String?) {
        val pill = pillView ?: return
        if (text.isNullOrBlank()) {
            pill.visibility = View.GONE
        } else {
            pill.text = text
            pill.visibility = View.VISIBLE
        }
    }

    fun dismiss() {
        dockView?.let { runCatching { windowManager.removeView(it) } }
        pillView?.let { runCatching { windowManager.removeView(it) } }
        dockView = null
        pillView = null
        toggleBtn = null
        muteBtn = null
        dockParams = null
    }
}
