package com.adwatcher.overlay.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class WatcherPhase {
    PAUSED,
    WATCHING,
    AD_WAITING_COUNTDOWN,
    DISMISSING_AD,
    COOLDOWN
}

data class WatcherUiState(
    val overlayRunning: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val watchingEnabled: Boolean = true,
    val aggressiveMode: Boolean = false,
    val autoBackFromStore: Boolean = true,
    val phase: WatcherPhase = WatcherPhase.WATCHING,
    val statusMessage: String = "Ready — open a game to watch for ads.",
    val adsClosedCount: Int = 0,
    val recentLogs: List<String> = emptyList()
)

object WatcherStateBus {

    private const val MAX_LOG_LINES = 12
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val _state = MutableStateFlow(WatcherUiState())
    val state: StateFlow<WatcherUiState> = _state.asStateFlow()

    @Volatile
    var manualScanTrigger: (() -> Unit)? = null

    fun setOverlayRunning(running: Boolean) {
        _state.update { it.copy(overlayRunning = running) }
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _state.update { it.copy(accessibilityConnected = connected) }
        log(if (connected) "Accessibility service connected" else "Accessibility service disconnected")
    }

    fun setWatchingEnabled(enabled: Boolean) {
        _state.update {
            it.copy(
                watchingEnabled = enabled,
                phase = if (enabled) WatcherPhase.WATCHING else WatcherPhase.PAUSED,
                statusMessage = if (enabled) "Watching game for ads..." else "Paused by user"
            )
        }
        log(if (enabled) "Auto-close resumed" else "Auto-close paused")
    }

    fun setAggressiveMode(enabled: Boolean) {
        _state.update { it.copy(aggressiveMode = enabled) }
        log(if (enabled) "Switched to Aggressive Mode" else "Switched to Smart Ad Mode")
    }

    fun setAutoBackFromStore(enabled: Boolean) {
        _state.update { it.copy(autoBackFromStore = enabled) }
    }

    fun updatePhase(phase: WatcherPhase, message: String) {
        _state.update { it.copy(phase = phase, statusMessage = message) }
    }

    fun recordAdDismissed(detail: String) {
        _state.update {
            it.copy(
                adsClosedCount = it.adsClosedCount + 1,
                phase = WatcherPhase.COOLDOWN,
                statusMessage = detail
            )
        }
        log(detail)
    }

    fun log(message: String) {
        val stamped = "[${timeFormat.format(Date())}] $message"
        _state.update { current ->
            val updated = (listOf(stamped) + current.recentLogs).take(MAX_LOG_LINES)
            current.copy(recentLogs = updated)
        }
    }

    fun requestManualScan() {
        val trigger = manualScanTrigger
        if (trigger != null) {
            trigger.invoke()
        } else {
            log("Accessibility service is not active")
        }
    }
}
