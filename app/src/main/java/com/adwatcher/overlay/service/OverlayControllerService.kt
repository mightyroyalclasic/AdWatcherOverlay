package com.adwatcher.overlay.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.adwatcher.overlay.R
import com.adwatcher.overlay.data.WatcherPhase
import com.adwatcher.overlay.data.WatcherPrefs
import com.adwatcher.overlay.data.WatcherStateBus
import com.adwatcher.overlay.data.WatcherUiState
import com.adwatcher.overlay.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayControllerService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: WatcherPrefs
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = WatcherPrefs(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundNotification()
        if (overlayView == null) {
            attachOverlayView()
            observeState()
        }
        WatcherStateBus.setOverlayRunning(true)
        return START_STICKY
    }

    override fun onDestroy() {
        WatcherStateBus.setOverlayRunning(false)
        serviceScope.cancel()
        overlayView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        overlayView = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun attachOverlayView() {
        val view = LayoutInflater.from(this).inflate(R.layout.view_floating_overlay, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 180
        }

        val collapsedPill = view.findViewById<View>(R.id.layoutCollapsedPill)
        val expandedPanel = view.findViewById<View>(R.id.layoutExpandedPanel)
        val panelHeader = view.findViewById<View>(R.id.layoutPanelHeader)

        val btnCollapse = view.findViewById<TextView>(R.id.btnCollapsePanel)
        val btnToggleWatch = view.findViewById<TextView>(R.id.btnOverlayToggleWatch)
        val btnCloseNow = view.findViewById<TextView>(R.id.btnOverlayCloseNow)
        val btnToggleMode = view.findViewById<TextView>(R.id.btnOverlayToggleMode)
        val btnToggleAutoBack = view.findViewById<TextView>(R.id.btnOverlayToggleAutoBack)
        val btnStop = view.findViewById<TextView>(R.id.btnOverlayStop)

        installDragTouchListener(collapsedPill, params, onTap = {
            collapsedPill.visibility = View.GONE
            expandedPanel.visibility = View.VISIBLE
        })
        installDragTouchListener(panelHeader, params, onTap = null)

        btnCollapse.setOnClickListener {
            expandedPanel.visibility = View.GONE
            collapsedPill.visibility = View.VISIBLE
        }

        btnToggleWatch.setOnClickListener {
            val next = !WatcherStateBus.state.value.watchingEnabled
            WatcherStateBus.setWatchingEnabled(next)
        }

        btnCloseNow.setOnClickListener {
            WatcherStateBus.requestManualScan()
        }

        btnToggleMode.setOnClickListener {
            val next = !WatcherStateBus.state.value.aggressiveMode
            prefs.aggressiveMode = next
            WatcherStateBus.setAggressiveMode(next)
        }

        btnToggleAutoBack.setOnClickListener {
            val next = !WatcherStateBus.state.value.autoBackFromStore
            prefs.autoBackFromStore = next
            WatcherStateBus.setAutoBackFromStore(next)
        }

        btnStop.setOnClickListener {
            stopSelf()
        }

        overlayView = view
        layoutParams = params
        windowManager.addView(view, params)
    }

    private fun installDragTouchListener(
        target: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)?
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isDragging = true
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    overlayView?.let { windowManager.updateViewLayout(it, params) }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        onTap?.invoke()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun observeState() {
        serviceScope.launch {
            WatcherStateBus.state.collectLatest { state ->
                renderState(state)
            }
        }
    }

    private fun renderState(state: WatcherUiState) {
        val view = overlayView ?: return
        val dotColorRes = when {
            !state.accessibilityConnected -> R.color.accent_red
            !state.watchingEnabled -> R.color.text_secondary
            state.phase == WatcherPhase.AD_WAITING_COUNTDOWN -> R.color.accent_amber
            state.phase == WatcherPhase.DISMISSING_AD -> R.color.accent_cyan
            else -> R.color.accent_green
        }
        val dotColor = ContextCompat.getColor(this, dotColorRes)

        listOf(
            view.findViewById<View>(R.id.viewStatusDot),
            view.findViewById<View>(R.id.viewPanelStatusDot)
        ).forEach { dot ->
            (dot.background.mutate() as? GradientDrawable)?.setColor(dotColor)
        }

        val pillLabel = view.findViewById<TextView>(R.id.tvPillLabel)
        pillLabel.text = if (state.watchingEnabled) {
            "AD: ON (${state.adsClosedCount})"
        } else {
            "AD: OFF (${state.adsClosedCount})"
        }

        val tvStatus = view.findViewById<TextView>(R.id.tvPanelStatus)
        tvStatus.text = if (!state.accessibilityConnected) {
            "Enable Accessibility Service in Settings"
        } else {
            state.statusMessage
        }

        val btnWatch = view.findViewById<TextView>(R.id.btnOverlayToggleWatch)
        btnWatch.text = getString(
            if (state.watchingEnabled) R.string.overlay_watching else R.string.overlay_paused
        )
        btnWatch.setTextColor(
            ContextCompat.getColor(
                this,
                if (state.watchingEnabled) R.color.accent_green else R.color.accent_amber
            )
        )

        val btnMode = view.findViewById<TextView>(R.id.btnOverlayToggleMode)
        btnMode.text = if (state.aggressiveMode) {
            "Mode: Aggressive (WebView)"
        } else {
            "Mode: Smart Ad Detection"
        }

        val btnAutoBack = view.findViewById<TextView>(R.id.btnOverlayToggleAutoBack)
        btnAutoBack.text = if (state.autoBackFromStore) {
            "Auto-Back Store: ON"
        } else {
            "Auto-Back Store: OFF"
        }

        val tvCounter = view.findViewById<TextView>(R.id.tvPanelCounter)
        tvCounter.text = "Closed: ${state.adsClosedCount}"
    }

    companion object {
        const val ACTION_STOP = "com.adwatcher.overlay.ACTION_STOP"
        private const val CHANNEL_ID = "ad_watcher_overlay_channel"
        private const val NOTIFICATION_ID = 4041
    }
}
