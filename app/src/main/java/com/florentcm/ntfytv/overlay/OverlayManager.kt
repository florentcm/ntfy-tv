package com.florentcm.ntfytv.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.florentcm.ntfytv.R
import com.florentcm.ntfytv.data.NtfyMessage
import com.florentcm.ntfytv.data.OverlayPosition
import com.florentcm.ntfytv.data.OverlaySettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class OverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private var containerView: LinearLayout? = null
    private var currentPosition: OverlayPosition? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun showNotification(message: NtfyMessage, settings: OverlaySettings) {
        if (!canDrawOverlays()) return
        if (message.priority < settings.minPriority) return

        mainHandler.post {
            showOnMainThread(message, settings)
        }
    }

    fun clearAll() {
        mainHandler.post {
            detachContainer()
        }
    }

    private fun showOnMainThread(message: NtfyMessage, settings: OverlaySettings) {
        if (currentPosition != settings.position) {
            detachContainer()
        }

        val container = ensureContainer(settings.position) ?: return

        // Enforce maximum stacked notifications
        while (container.childCount >= settings.maxVisible) {
            container.removeViewAt(0)
        }

        val card = LayoutInflater.from(context)
            .inflate(R.layout.view_overlay_notification, container, false)

        val priorityBar = card.findViewById<View>(R.id.overlayPriorityBar)
        val tvTopic = card.findViewById<TextView>(R.id.overlayTopic)
        val tvPriorityBadge = card.findViewById<TextView>(R.id.overlayPriorityBadge)
        val tvTime = card.findViewById<TextView>(R.id.overlayTime)
        val tvTitle = card.findViewById<TextView>(R.id.overlayTitle)
        val tvMessage = card.findViewById<TextView>(R.id.overlayMessage)
        val tvTags = card.findViewById<TextView>(R.id.overlayTags)

        val priorityColorRes = when (message.priority) {
            5 -> R.color.priority_max
            4 -> R.color.priority_high
            3 -> R.color.priority_default
            2 -> R.color.priority_low
            else -> R.color.priority_min
        }
        val priorityColor = ContextCompat.getColor(context, priorityColorRes)
        priorityBar.setBackgroundColor(priorityColor)

        tvTopic.text = message.topic
        tvTime.text = timeFormat.format(Date(message.timeEpochSec * 1000L))
        tvTitle.text = message.title.ifBlank { message.topic }

        if (message.message.isNotBlank()) {
            tvMessage.text = message.message
            tvMessage.visibility = View.VISIBLE
        } else {
            tvMessage.visibility = View.GONE
        }

        when (message.priority) {
            5 -> {
                tvPriorityBadge.text = "URGENT"
                tvPriorityBadge.setTextColor(priorityColor)
                tvPriorityBadge.visibility = View.VISIBLE
            }
            4 -> {
                tvPriorityBadge.text = "HIGH"
                tvPriorityBadge.setTextColor(priorityColor)
                tvPriorityBadge.visibility = View.VISIBLE
            }
            else -> tvPriorityBadge.visibility = View.GONE
        }

        if (message.tags.isNotEmpty()) {
            tvTags.text = message.tags.joinToString("  •  ") { "#$it" }
            tvTags.visibility = View.VISIBLE
        } else {
            tvTags.visibility = View.GONE
        }

        val lp = LinearLayout.LayoutParams(
            dpToPx(380),
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dpToPx(10)
        }
        card.layoutParams = lp

        val isRightSide = settings.position == OverlayPosition.TOP_RIGHT ||
            settings.position == OverlayPosition.BOTTOM_RIGHT
        val slideOffset = dpToPx(if (isRightSide) 48 else -48).toFloat()

        card.alpha = 0f
        card.translationX = slideOffset

        container.addView(card)

        card.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        val displayDurationMs = (settings.durationSeconds.coerceIn(3, 30) * 1000L) +
            if (message.priority >= 5) 4_000L else 0L

        mainHandler.postDelayed({
            dismissCard(container, card, slideOffset)
        }, displayDurationMs)
    }

    private fun dismissCard(container: LinearLayout, card: View, slideOffset: Float) {
        if (card.parent !== container) return
        card.animate()
            .alpha(0f)
            .translationX(slideOffset)
            .setDuration(220L)
            .withEndAction {
                container.removeView(card)
                if (container.childCount == 0 && container === containerView) {
                    detachContainer()
                }
            }
            .start()
    }

    private fun ensureContainer(position: OverlayPosition): LinearLayout? {
        containerView?.let { return it }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val gravity = when (position) {
            OverlayPosition.TOP_RIGHT -> Gravity.TOP or Gravity.END
            OverlayPosition.TOP_LEFT -> Gravity.TOP or Gravity.START
            OverlayPosition.BOTTOM_RIGHT -> Gravity.BOTTOM or Gravity.END
            OverlayPosition.BOTTOM_LEFT -> Gravity.BOTTOM or Gravity.START
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            // Overscan-safe margins for Android TV screens
            x = dpToPx(36)
            y = dpToPx(28)
        }

        return try {
            windowManager.addView(container, params)
            containerView = container
            currentPosition = position
            container
        } catch (_: Exception) {
            null
        }
    }

    private fun detachContainer() {
        containerView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        containerView = null
        currentPosition = null
    }

    private fun dpToPx(dp: Int): Int {
        val density = context.resources.displayMetrics.density
        return (dp * density + 0.5f).toInt()
    }
}
