package com.adioclock

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat

class CountdownOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "adio_clock_channel"
        private const val NOTIFICATION_ID = 1
        private const val DEFAULT_DURATION_MS = 5 * 60 * 1000L // 5 minutes
        private const val UPDATE_INTERVAL_MS = 16L // ~60fps, smooth enough
        private const val OVERLAY_WIDTH = 350 // dp
        private const val OVERLAY_HEIGHT = 50  // dp
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var countdownText: TextView? = null
    private var statusText: TextView? = null

    private var totalDurationMs: Long = DEFAULT_DURATION_MS
    private var remainingMs: Long = DEFAULT_DURATION_MS
    private var isRunning: Boolean = false
    private var elapsedRealtimeAtStart: Long = 0L
    private var remainingWhenPaused: Long = DEFAULT_DURATION_MS

    private val handler = Handler(Looper.getMainLooper())
    private val updateRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                val elapsed = SystemClock.elapsedRealtime() - elapsedRealtimeAtStart
                remainingMs = remainingWhenPaused - elapsed
                if (remainingMs <= 0) {
                    remainingMs = 0
                    isRunning = false
                    updateDisplay()
                    updateStatusDisplay()
                    return
                }
                updateDisplay()
                handler.postDelayed(this, UPDATE_INTERVAL_MS)
            }
        }
    }

    // Drag state
    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isDragging = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, createNotification())
        showOverlay()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(updateRunnable)
        if (overlayView != null && windowManager != null) {
            try {
                windowManager?.removeView(overlayView)
            } catch (_: Exception) {}
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val density = resources.displayMetrics.density
        val widthPx = (OVERLAY_WIDTH * density).toInt()
        val heightPx = (OVERLAY_HEIGHT * density).toInt()

        // Main container with semi-transparent dark background
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xB3000000.toInt()) // 70% opacity black = 30% transparent
            setPadding(
                (12 * density).toInt(),
                (4 * density).toInt(),
                (8 * density).toInt(),
                (4 * density).toInt()
            )
        }

        // Countdown text - fixed width, monospace for anti-flicker
        countdownText = TextView(this).apply {
            text = formatTime(remainingMs)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 18f
            typeface = android.graphics.Typeface.MONOSPACE
            setSingleLine(true)
            // Fixed width to prevent layout jumps during digit changes
            val textWidthPx = (260 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(textWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        }

        // Status indicator (play/pause icon text)
        statusText = TextView(this).apply {
            text = "▶"
            setTextColor(0xFF4FC3F7.toInt()) // Light blue accent
            textSize = 20f
            setPadding((8 * density).toInt(), 0, 0, 0)
            setOnClickListener {
                togglePlayPause()
            }
        }

        // Reset button
        val resetBtn = TextView(this).apply {
            text = "↺"
            setTextColor(0xFFAAAAAA.toInt())
            textSize = 18f
            setPadding((8 * density).toInt(), 0, 0, 0)
            setOnClickListener {
                resetCountdown()
            }
        }

        container.addView(countdownText)
        container.addView(statusText)
        container.addView(resetBtn)

        // Touch handling: drag the overlay or tap buttons
        container.setOnTouchListener { view, event ->
            val layoutParams = overlayView?.layoutParams as? WindowManager.LayoutParams
                ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    isDragging = false
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (dx * dx + dy * dy > 100) isDragging = true
                    if (isDragging) {
                        layoutParams.x = initialX + dx.toInt()
                        layoutParams.y = initialY - dy.toInt() // top=0 at top
                        windowManager?.updateViewLayout(overlayView, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    !isDragging // consume if not dragging (let click through)
                }
                else -> false
            }
        }

        overlayView = container

        val params = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 100
        }

        windowManager?.addView(overlayView, params)

        // Auto-start countdown
        startCountdown()
    }

    private fun startCountdown() {
        isRunning = true
        elapsedRealtimeAtStart = SystemClock.elapsedRealtime()
        handler.post(updateRunnable)
        updateStatusDisplay()
    }

    private fun togglePlayPause() {
        if (isRunning) {
            // Pause
            isRunning = false
            remainingWhenPaused = remainingMs
            handler.removeCallbacks(updateRunnable)
        } else {
            // Resume or restart if finished
            if (remainingMs <= 0) {
                remainingWhenPaused = totalDurationMs
                remainingMs = totalDurationMs
            } else {
                remainingWhenPaused = remainingMs
            }
            isRunning = true
            elapsedRealtimeAtStart = SystemClock.elapsedRealtime()
            handler.post(updateRunnable)
        }
        updateStatusDisplay()
    }

    private fun resetCountdown() {
        isRunning = false
        handler.removeCallbacks(updateRunnable)
        remainingMs = totalDurationMs
        remainingWhenPaused = totalDurationMs
        updateDisplay()
        updateStatusDisplay()
    }

    @SuppressLint("DefaultLocale")
    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = (totalSeconds / 60).toInt()
        val seconds = (totalSeconds % 60).toInt()
        val millis = (ms % 1000).toInt()
        return String.format("%02d:%02d.%03d", minutes, seconds, millis)
    }

    private fun updateDisplay() {
        countdownText?.text = formatTime(remainingMs)
    }

    private fun updateStatusDisplay() {
        statusText?.text = if (isRunning) "⏸" else "▶"
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "阿刁时钟",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "悬浮倒计时服务"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("阿刁时钟")
            .setContentText("悬浮倒计时运行中")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
