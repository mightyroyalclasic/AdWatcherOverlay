package com.adwatcher.overlay.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.adwatcher.overlay.data.WatcherPhase
import com.adwatcher.overlay.data.WatcherPrefs
import com.adwatcher.overlay.data.WatcherStateBus
import com.adwatcher.overlay.detector.AdCloseDetector
import com.adwatcher.overlay.detector.DecisionType
import com.adwatcher.overlay.detector.NodeBounds
import com.adwatcher.overlay.detector.NodeSnapshot
import com.adwatcher.overlay.detector.ScreenSnapshot

class AdWatcherAccessibilityService : AccessibilityService() {

    private lateinit var prefs: WatcherPrefs
    private val detector = AdCloseDetector()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lastScanTimeMs: Long = 0L
    private var lastWindowClassName: String? = null
    private val pendingScanRunnable = Runnable { performScan(forceManual = false) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = WatcherPrefs(this)
        WatcherStateBus.setAggressiveMode(prefs.aggressiveMode)
        WatcherStateBus.setAutoBackFromStore(prefs.autoBackFromStore)
        WatcherStateBus.setAccessibilityConnected(true)
        WatcherStateBus.manualScanTrigger = {
            mainHandler.post { performScan(forceManual = true) }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastWindowClassName = event.className?.toString()
        }

        val state = WatcherStateBus.state.value
        if (!state.watchingEnabled) return

        val now = System.currentTimeMillis()
        val elapsed = now - lastScanTimeMs
        if (elapsed >= MIN_SCAN_INTERVAL_MS) {
            mainHandler.removeCallbacks(pendingScanRunnable)
            performScan(forceManual = false)
        } else {
            mainHandler.removeCallbacks(pendingScanRunnable)
            mainHandler.postDelayed(pendingScanRunnable, MIN_SCAN_INTERVAL_MS - elapsed)
        }
    }

    override fun onInterrupt() {
        mainHandler.removeCallbacks(pendingScanRunnable)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(pendingScanRunnable)
        WatcherStateBus.manualScanTrigger = null
        WatcherStateBus.setAccessibilityConnected(false)
        super.onDestroy()
    }

    private fun performScan(forceManual: Boolean) {
        lastScanTimeMs = System.currentTimeMillis()
        val root = rootInActiveWindow ?: return
        val pkgName = root.packageName?.toString().orEmpty()
        if (pkgName.isEmpty()) return

        val metrics = resources.displayMetrics
        val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
        val snapshots = ArrayList<NodeSnapshot>(64)

        collectNodes(
            node = root,
            depth = 0,
            outSnapshots = snapshots,
            outNodeMap = nodeMap
        )

        val screenSnapshot = ScreenSnapshot(
            packageName = pkgName,
            windowClassName = lastWindowClassName,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            density = metrics.density,
            nodes = snapshots
        )

        val state = WatcherStateBus.state.value
        val decision = detector.evaluate(
            snapshot = screenSnapshot,
            nowMs = System.currentTimeMillis(),
            targetPackages = prefs.targetPackages,
            aggressiveMode = state.aggressiveMode,
            autoBackFromStore = state.autoBackFromStore,
            cooldownMs = prefs.tapCooldownMs,
            forceManualScan = forceManual
        )

        when (decision.type) {
            DecisionType.TAP_CLOSE -> {
                val target = decision.targetNode ?: return
                WatcherStateBus.updatePhase(WatcherPhase.DISMISSING_AD, "Closing ad (${decision.reason})")
                val liveNode = nodeMap[target.id]
                val clicked = tryClickNodeOrParent(liveNode)
                if (clicked) {
                    WatcherStateBus.recordAdDismissed("Closed ad via click (${decision.reason})")
                } else {
                    dispatchTapGesture(target.bounds.centerX, target.bounds.centerY) { success ->
                        if (success) {
                            WatcherStateBus.recordAdDismissed("Closed ad via gesture (${decision.reason})")
                        } else {
                            WatcherStateBus.log("Tap gesture was cancelled")
                        }
                    }
                }
            }

            DecisionType.PRESS_BACK_FROM_STORE -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                WatcherStateBus.recordAdDismissed("Returned from Play Store redirect")
            }

            DecisionType.WAIT_COUNTDOWN -> {
                WatcherStateBus.updatePhase(WatcherPhase.AD_WAITING_COUNTDOWN, decision.reason)
            }

            DecisionType.NONE -> {
                if (forceManual) {
                    WatcherStateBus.log("Manual scan: no close button found")
                } else if (state.watchingEnabled && state.phase != WatcherPhase.WATCHING) {
                    WatcherStateBus.updatePhase(WatcherPhase.WATCHING, "Watching game for ads...")
                }
            }
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        outSnapshots: MutableList<NodeSnapshot>,
        outNodeMap: MutableMap<Int, AccessibilityNodeInfo>
    ) {
        if (depth > MAX_TREE_DEPTH || outSnapshots.size >= MAX_NODES_PER_SCAN) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val id = outSnapshots.size
        outNodeMap[id] = node

        outSnapshots.add(
            NodeSnapshot(
                id = id,
                viewIdResourceName = node.viewIdResourceName,
                className = node.className?.toString(),
                text = node.text?.toString(),
                contentDescription = node.contentDescription?.toString(),
                bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom),
                isClickable = node.isClickable,
                isEnabled = node.isEnabled,
                isVisibleToUser = node.isVisibleToUser
            )
        )

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            collectNodes(child, depth + 1, outSnapshots, outNodeMap)
        }
    }

    private fun tryClickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        var hops = 0
        while (current != null && hops < 4) {
            if (current.isClickable && current.isEnabled) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = current.parent
            hops++
        }
        return false
    }

    private fun dispatchTapGesture(x: Int, y: Int, onDone: (Boolean) -> Unit) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            },
            null
        )
        if (!dispatched) {
            onDone(false)
        }
    }

    companion object {
        private const val MIN_SCAN_INTERVAL_MS = 450L
        private const val MAX_TREE_DEPTH = 30
        private const val MAX_NODES_PER_SCAN = 350
    }
}
