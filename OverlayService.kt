// OverlayService.kt
package com.matcha.chessoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Shows a small draggable overlay bubble. Tapping it reads whatever chess
 * position is currently on screen (meant to be used on a post-game review /
 * analysis board) and asks the Stockfish bridge for the best lines, then
 * shows them in the bubble. This is deliberately on-demand rather than a
 * background polling loop: a review tool should analyze the position the
 * user is currently looking at, not re-analyze every second regardless of
 * what's on screen.
 */
class OverlayService : Service() {

    companion object {
        const val EXTRA_ENDPOINT = "endpoint"
        private const val NOTIF_CHANNEL_ID = "overlay"
        private const val NOTIF_ID = 1
    }

    private lateinit var wm: WindowManager
    private lateinit var bubble: TextView
    private lateinit var layoutParams: WindowManager.LayoutParams
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var analyzeJob: Job? = null
    private lateinit var engine: StockfishClient

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        bubble = TextView(this).apply {
            text = getString(R.string.overlay_idle_text)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC000000"))
            textSize = 14f
            setPadding(24, 16, 24, 16)
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 200
        }

        setupDragAndTap()
        wm.addView(bubble, layoutParams)
        startForeground(NOTIF_ID, buildNotification(getString(R.string.notif_text_idle)))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val endpoint = intent?.getStringExtra(EXTRA_ENDPOINT) ?: getString(R.string.endpoint_default)
        engine = StockfishClient(endpoint = endpoint)
        return START_STICKY
    }

    /** Drag to move the bubble; a tap (small movement, short time) triggers analysis. */
    private fun setupDragAndTap() {
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        var startParamX = 0
        var startParamY = 0

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    downTime = System.currentTimeMillis()
                    startParamX = layoutParams.x
                    startParamY = layoutParams.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    layoutParams.x = startParamX + dx
                    layoutParams.y = startParamY + dy
                    runCatching { wm.updateViewLayout(bubble, layoutParams) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val movedFar = abs(event.rawX - downX) > 12 || abs(event.rawY - downY) > 12
                    val heldLong = System.currentTimeMillis() - downTime > 400
                    if (!movedFar && !heldLong) {
                        analyzeCurrentPosition()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun analyzeCurrentPosition() {
        if (analyzeJob?.isActive == true) return // avoid overlapping requests
        analyzeJob = scope.launch {
            bubble.text = getString(R.string.notif_text_analyzing)
            updateNotification(getString(R.string.notif_text_analyzing))

            val result = withContext(Dispatchers.Default) {
                FenReader.readFenFromAccessibility()
            }

            when (result) {
                is FenReader.FenResult.Failure -> {
                    val msg = when (result.error) {
                        FenReader.FenError.NO_ACCESSIBILITY_SERVICE ->
                            getString(R.string.overlay_error_no_accessibility)
                        FenReader.FenError.NO_BOARD_FOUND ->
                            getString(R.string.overlay_error_no_board)
                        FenReader.FenError.INVALID_POSITION ->
                            getString(R.string.overlay_error_invalid_position)
                    }
                    bubble.text = msg
                    updateNotification(getString(R.string.notif_text_idle))
                }
                is FenReader.FenResult.Success -> {
                    try {
                        val moves = withContext(Dispatchers.IO) {
                            engine.analyze(result.fen, depth = 18, multipv = 3)
                        }
                        val suffix = if (result.turnWasGuessed)
                            getString(R.string.overlay_turn_guessed_suffix) else ""
                        val label = moves.mapIndexed { i, m ->
                            val eval = m.mateIn?.let { "M$it" }
                                ?: m.scoreCp?.let { "%.2f".format(it / 100.0) } ?: "?"
                            "${i + 1}. ${m.uci}  ($eval)"
                        }.joinToString("\n") + suffix
                        bubble.text = label
                    } catch (e: Exception) {
                        bubble.text = getString(R.string.overlay_error_engine, e.message ?: e.toString())
                    }
                    updateNotification(getString(R.string.notif_text_idle))
                }
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(NOTIF_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        NOTIF_CHANNEL_ID,
                        getString(R.string.notif_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
        return NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(NOTIF_ID, buildNotification(text)) }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        runCatching { wm.removeView(bubble) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
