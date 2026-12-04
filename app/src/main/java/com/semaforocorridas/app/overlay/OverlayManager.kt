package com.semaforocorridas.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.semaforocorridas.app.domain.EvaluationResult
import com.semaforocorridas.app.domain.TrafficLight
import java.util.Locale
import kotlin.math.abs

/**
 * Overlay flutuante compacto e arrastável construído com Views nativas leves
 * (sem Compose no WindowManager) para consumo mínimo de RAM e bateria.
 */
class OverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var lastX: Int = 24
    private var lastY: Int = 180

    private val dismissRunnable = Runnable { hide() }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun show(result: EvaluationResult, timeoutSeconds: Int = 15) {
        if (!canDrawOverlays()) return

        mainHandler.post {
            mainHandler.removeCallbacks(dismissRunnable)
            removeViewInternal()

            val view = buildOverlayCard(result)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = lastX
                y = lastY
            }

            attachDragListener(view, params)

            try {
                windowManager.addView(view, params)
                rootView = view
                layoutParams = params
                val timeoutMs = timeoutSeconds.coerceIn(3, 60) * 1000L
                mainHandler.postDelayed(dismissRunnable, timeoutMs)
            } catch (_: Exception) {
                rootView = null
                layoutParams = null
            }
        }
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(dismissRunnable)
            removeViewInternal()
        }
    }

    fun isShowing(): Boolean = rootView != null

    private fun removeViewInternal() {
        val current = rootView ?: return
        try {
            windowManager.removeView(current)
        } catch (_: Exception) {
            // View já removida pelo sistema
        } finally {
            rootView = null
            layoutParams = null
        }
    }

    private fun buildOverlayCard(result: EvaluationResult): View {
        val (bgColor, badgeColor) = when (result.light) {
            TrafficLight.GREEN -> Color.parseColor("#14532D") to Color.parseColor("#22C55E")
            TrafficLight.YELLOW -> Color.parseColor("#78350F") to Color.parseColor("#F59E0B")
            TrafficLight.RED -> Color.parseColor("#7F1D1D") to Color.parseColor("#EF4444")
            TrafficLight.NEUTRAL -> Color.parseColor("#334155") to Color.parseColor("#94A3B8")
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(14)
            val padV = dp(10)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(2), badgeColor)
            }
            elevation = dp(8).toFloat()
        }

        // Cabeçalho: Plataforma + Motivo curto (se houver) + Botão Fechar
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val platformLabel = TextView(context).apply {
            text = result.platform.displayName.uppercase(Locale("pt", "BR"))
            setTextColor(badgeColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        }
        headerRow.addView(platformLabel)

        if (!result.reason.isNullOrBlank()) {
            val reasonLabel = TextView(context).apply {
                text = " • ${result.reason}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(4), 0, dp(8), 0)
            }
            headerRow.addView(reasonLabel)
        }

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), 1, 1f)
        }
        headerRow.addView(spacer)

        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(2), dp(2), dp(2))
            setOnClickListener { hide() }
        }
        headerRow.addView(closeBtn)
        container.addView(headerRow)

        if (result.isPartialRead) {
            val partialText = TextView(context).apply {
                text = "Leitura parcial"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(4), 0, dp(2))
            }
            container.addView(partialText)

            val hintText = TextView(context).apply {
                text = "Dados incompletos na tela"
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }
            container.addView(hintText)
            return container
        }

        // Linha principal (< 1 segundo): R$/h líquido em destaque
        val hourlyText = TextView(context).apply {
            text = "${formatBrl(result.netPerHourBrl)}/h"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(2))
        }
        container.addView(hourlyText)

        // Linha secundária: R$/km líquido + Lucro R$
        val metricsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val perKmText = TextView(context).apply {
            text = "${formatBrl(result.netPerKmBrl)}/km"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, dp(10), 0)
        }
        metricsRow.addView(perKmText)

        val profitText = TextView(context).apply {
            text = "Lucro ${formatBrl(result.netProfitBrl)}"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        metricsRow.addView(profitText)
        container.addView(metricsRow)

        return container
    }

    private fun attachDragListener(view: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 4 || abs(dy) > 4) {
                        params.x = initialX + dx
                        params.y = initialY + dy
                        lastX = params.x
                        lastY = params.y
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    private fun formatBrl(value: Double): String {
        return String.format(Locale("pt", "BR"), "R$ %.2f", value)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
