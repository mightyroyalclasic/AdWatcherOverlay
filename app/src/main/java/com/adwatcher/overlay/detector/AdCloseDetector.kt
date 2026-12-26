package com.adwatcher.overlay.detector

import kotlin.math.abs

/**
 * Immutable snapshot of an Android AccessibilityNodeInfo so the detection engine
 * remains 100% pure Kotlin and unit-testable without Android framework mocks.
 */
data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isValid: Boolean get() = width > 0 && height > 0
}

data class NodeSnapshot(
    val id: Int,
    val viewIdResourceName: String?,
    val className: String?,
    val text: String?,
    val contentDescription: String?,
    val bounds: NodeBounds,
    val isClickable: Boolean,
    val isEnabled: Boolean,
    val isVisibleToUser: Boolean
)

data class ScreenSnapshot(
    val packageName: String,
    val windowClassName: String?,
    val screenWidth: Int,
    val screenHeight: Int,
    val density: Float,
    val nodes: List<NodeSnapshot>
)

enum class DecisionType {
    NONE,
    WAIT_COUNTDOWN,
    TAP_CLOSE,
    PRESS_BACK_FROM_STORE
}

data class DetectorDecision(
    val type: DecisionType,
    val targetNode: NodeSnapshot? = null,
    val score: Int = 0,
    val reason: String = ""
)

class AdCloseDetector {

    private var lastAdSeenTimeMs: Long = 0L
    private var lastTapTimeMs: Long = 0L
    private var lastTappedBounds: NodeBounds? = null
    private var consecutiveSameBoundsTaps: Int = 0

    fun resetSession() {
        lastAdSeenTimeMs = 0L
        lastTapTimeMs = 0L
        lastTappedBounds = null
        consecutiveSameBoundsTaps = 0
    }

    fun evaluate(
        snapshot: ScreenSnapshot,
        nowMs: Long,
        targetPackages: Set<String>,
        aggressiveMode: Boolean,
        autoBackFromStore: Boolean,
        cooldownMs: Long,
        forceManualScan: Boolean = false
    ): DetectorDecision {
        val pkg = snapshot.packageName

        // Never interact with our own app or system UI
        if (pkg == OWN_PACKAGE || pkg in IGNORED_SYSTEM_PACKAGES) {
            return DetectorDecision(DecisionType.NONE, reason = "Ignored system/own package")
        }

        // Bounce back if an ad just redirected the user to Google Play Store
        if (autoBackFromStore && pkg in STORE_REDIRECT_PACKAGES) {
            val recentlyInAd = (nowMs - lastAdSeenTimeMs) in 0L..STORE_BOUNCE_WINDOW_MS
            if (recentlyInAd && (nowMs - lastTapTimeMs) >= cooldownMs) {
                lastTapTimeMs = nowMs
                return DetectorDecision(
                    type = DecisionType.PRESS_BACK_FROM_STORE,
                    reason = "Ad redirected to store ($pkg); pressing Back"
                )
            }
            return DetectorDecision(DecisionType.NONE, reason = "Store opened outside ad window")
        }

        // Respect game allowlist if user configured specific target games
        if (!forceManualScan && targetPackages.isNotEmpty() && pkg !in targetPackages) {
            return DetectorDecision(DecisionType.NONE, reason = "Package not in target game allowlist")
        }

        // Enforce cooldown between automatic taps
        if (!forceManualScan && (nowMs - lastTapTimeMs) < cooldownMs) {
            return DetectorDecision(DecisionType.NONE, reason = "Cooling down after recent tap")
        }

        val adContext = isLikelyAdScreen(snapshot)
        if (adContext) {
            lastAdSeenTimeMs = nowMs
        }

        if (!adContext && !aggressiveMode && !forceManualScan) {
            return DetectorDecision(DecisionType.NONE, reason = "No ad context detected")
        }

        val visibleNodes = snapshot.nodes.filter { it.isVisibleToUser && it.bounds.isValid }
        val hasActiveCountdown = visibleNodes.any { isCountdownNode(it, snapshot) }

        var bestNode: NodeSnapshot? = null
        var bestScore = 0
        var bestReason = ""

        for (node in visibleNodes) {
            val (score, reason) = scoreCloseCandidate(node, snapshot, adContext || forceManualScan)
            if (score > bestScore) {
                bestScore = score
                bestNode = node
                bestReason = reason
            }
        }

        val threshold = when {
            forceManualScan -> 55
            adContext -> 65
            else -> 85 // Higher bar in aggressive mode without explicit ad SDK signals
        }

        if (bestNode != null && bestScore >= threshold) {
            // If countdown is still running, only allow explicit "Skip" buttons (not premature X)
            if (hasActiveCountdown && !isExplicitSkipNode(bestNode) && !forceManualScan) {
                return DetectorDecision(
                    type = DecisionType.WAIT_COUNTDOWN,
                    reason = "Ad countdown still active — waiting before closing"
                )
            }

            // Guard against infinite tap loop on a stuck non-responsive button
            if (!forceManualScan && isSameRegion(bestNode.bounds, lastTappedBounds)) {
                if (consecutiveSameBoundsTaps >= MAX_RETRIES_SAME_REGION) {
                    return DetectorDecision(
                        type = DecisionType.NONE,
                        reason = "Paused retries on unresponsive button region"
                    )
                }
                consecutiveSameBoundsTaps += 1
            } else {
                consecutiveSameBoundsTaps = 1
                lastTappedBounds = bestNode.bounds
            }

            lastTapTimeMs = nowMs
            lastAdSeenTimeMs = nowMs
            return DetectorDecision(
                type = DecisionType.TAP_CLOSE,
                targetNode = bestNode,
                score = bestScore,
                reason = bestReason
            )
        }

        if (hasActiveCountdown && (adContext || aggressiveMode)) {
            return DetectorDecision(
                type = DecisionType.WAIT_COUNTDOWN,
                reason = "Watching ad countdown..."
            )
        }

        return DetectorDecision(DecisionType.NONE, reason = "No close/skip button ready yet")
    }

    internal fun isLikelyAdScreen(snapshot: ScreenSnapshot): Boolean {
        val windowClass = snapshot.windowClassName?.lowercase().orEmpty()
        if (AD_ACTIVITY_MARKERS.any { windowClass.contains(it) }) {
            return true
        }

        var adSignalHits = 0
        for (node in snapshot.nodes) {
            if (!node.isVisibleToUser) continue
            val resId = node.viewIdResourceName?.lowercase().orEmpty()
            val text = node.text?.trim()?.lowercase().orEmpty()
            val desc = node.contentDescription?.trim()?.lowercase().orEmpty()

            if (AD_RESOURCE_MARKERS.any { resId.contains(it) }) {
                return true
            }
            if (text in AD_EXACT_LABELS || desc in AD_EXACT_LABELS) {
                adSignalHits++
            } else if (AD_TEXT_MARKERS.any { text.contains(it) || desc.contains(it) }) {
                adSignalHits++
            }
            if (adSignalHits >= 2) return true
        }
        return false
    }

    internal fun isCountdownNode(node: NodeSnapshot, snapshot: ScreenSnapshot): Boolean {
        val combined = listOfNotNull(node.text, node.contentDescription)
            .joinToString(" ")
            .trim()
            .lowercase()
        if (combined.isEmpty()) return false

        if (COUNTDOWN_PHRASE_REGEX.containsMatchIn(combined)) {
            return true
        }

        // Pure numeric countdown like "5", "12s", "0:14" located near the top bar
        val isTopArea = snapshot.screenHeight > 0 &&
            node.bounds.top <= (snapshot.screenHeight * 0.22f)
        if (isTopArea && PURE_TIMER_REGEX.matches(combined)) {
            return true
        }

        return false
    }

    private fun isExplicitSkipNode(node: NodeSnapshot): Boolean {
        val text = node.text?.trim()?.lowercase().orEmpty()
        val desc = node.contentDescription?.trim()?.lowercase().orEmpty()
        val resId = node.viewIdResourceName?.lowercase().orEmpty()
        return text.contains("skip") || desc.contains("skip") || resId.contains("skip")
    }

    internal fun scoreCloseCandidate(
        node: NodeSnapshot,
        snapshot: ScreenSnapshot,
        strongAdContext: Boolean
    ): Pair<Int, String> {
        if (!node.isEnabled) return 0 to "Disabled node"

        val resId = node.viewIdResourceName?.lowercase().orEmpty()
        val text = node.text?.trim()?.lowercase().orEmpty()
        val desc = node.contentDescription?.trim()?.lowercase().orEmpty()
        val combined = "$text $desc $resId".trim()

        // Hard reject CTA / store / info / mute / countdown nodes
        if (REJECT_KEYWORDS.any { combined.contains(it) }) {
            return 0 to "Rejected CTA/info keyword"
        }
        if (isCountdownNode(node, snapshot)) {
            return 0 to "Rejected active countdown"
        }

        val density = snapshot.density.coerceAtLeast(1f)
        val widthDp = node.bounds.width / density
        val heightDp = node.bounds.height / density

        // Reject giant banners or tiny 1px tracking views
        if (widthDp < 12f || heightDp < 12f || widthDp > 180f || heightDp > 100f) {
            return 0 to "Bounds out of button range"
        }

        var score = 0
        val reasons = mutableListOf<String>()

        if (CLOSE_RESOURCE_IDS.any { resId.contains(it) }) {
            score += 60
            reasons += "close resId"
        }

        if (text in EXACT_CLOSE_TOKENS || desc in EXACT_CLOSE_TOKENS) {
            score += 65
            reasons += "exact close label"
        } else if (CLOSE_PHRASES.any { text.contains(it) || desc.contains(it) }) {
            score += 55
            reasons += "close phrase"
        }

        val inTopCorner = isTopCorner(node.bounds, snapshot.screenWidth, snapshot.screenHeight)
        if (inTopCorner) {
            score += 25
            reasons += "top corner"
        }

        val isSmallSquareIcon = widthDp in 18f..68f && heightDp in 18f..68f &&
            abs(widthDp - heightDp) <= 18f
        if (isSmallSquareIcon && inTopCorner) {
            score += 15
            reasons += "compact corner icon"
        }

        if (node.isClickable) {
            score += 15
            reasons += "clickable"
        } else if (strongAdContext && inTopCorner && score >= 55) {
            // WebView/Unity close buttons sometimes omit isClickable; gesture tap handles them
            score += 5
            reasons += "gesture-eligible"
        }

        // Prevent anonymous unlabeled corner icons from firing unless explicitly clickable + strong ad
        val hasLabelOrId = resId.isNotEmpty() || text.isNotEmpty() || desc.isNotEmpty()
        if (!hasLabelOrId && !(strongAdContext && inTopCorner && isSmallSquareIcon && node.isClickable)) {
            return 0 to "Unlabeled non-ad element"
        }

        return score to reasons.joinToString(", ")
    }

    private fun isTopCorner(bounds: NodeBounds, screenW: Int, screenH: Int): Boolean {
        if (screenW <= 0 || screenH <= 0) return false
        val inTopBand = bounds.top <= (screenH * 0.18f)
        val inLeftCorner = bounds.centerX <= (screenW * 0.24f)
        val inRightCorner = bounds.centerX >= (screenW * 0.76f)
        return inTopBand && (inLeftCorner || inRightCorner)
    }

    private fun isSameRegion(a: NodeBounds, b: NodeBounds?): Boolean {
        if (b == null) return false
        return abs(a.centerX - b.centerX) <= 24 && abs(a.centerY - b.centerY) <= 24
    }

    companion object {
        private const val OWN_PACKAGE = "com.adwatcher.overlay"
        private const val STORE_BOUNCE_WINDOW_MS = 6500L
        private const val MAX_RETRIES_SAME_REGION = 3

        private val IGNORED_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.sec.android.app.launcher",
            "com.miui.home",
            "com.android.settings"
        )

        private val STORE_REDIRECT_PACKAGES = setOf(
            "com.android.vending",
            "com.sec.android.app.samsungapps",
            "com.xiaomi.mipicks"
        )

        private val AD_ACTIVITY_MARKERS = listOf(
            "adactivity",
            "unityads",
            "unity3d.services.ads",
            "applovin",
            "ironsource",
            "vungle",
            "mbridge",
            "mintegral",
            "openadsdk",
            "pangle",
            "chartboost",
            "inmobi",
            "facebook.ads",
            "interstitial",
            "rewardedad"
        )

        private val AD_RESOURCE_MARKERS = listOf(
            "mraid_close",
            "al_close",
            "ia_tv_close",
            "tt_video_ad",
            "ad_close",
            "admob",
            "applovin",
            "ironsource",
            "mbridge",
            "vungle",
            "unity_ads",
            "ad_badge"
        )

        private val AD_EXACT_LABELS = setOf(
            "ad", "sponsored", "reward granted", "reward earned", "skip video", "close ad"
        )

        private val AD_TEXT_MARKERS = listOf(
            "reward granted",
            "reward earned",
            "reward in",
            "skip in",
            "sponsored",
            "install now",
            "google play",
            "why this ad",
            "adchoices"
        )

        private val CLOSE_RESOURCE_IDS = listOf(
            "close_button",
            "btn_close",
            "iv_close",
            "ad_close",
            "mraid_close",
            "al_close",
            "ia_tv_close",
            "tt_video_ad_close",
            "skip_button",
            "btn_skip",
            "dismiss_button",
            "close_btn",
            "skip_btn"
        )

        private val EXACT_CLOSE_TOKENS = setOf(
            "x", "×", "✕", "✖", "╳", "close", "skip", "dismiss", "cancel", "done", ">>", "»"
        )

        private val CLOSE_PHRASES = listOf(
            "close ad",
            "skip ad",
            "skip video",
            "no thanks",
            "dismiss ad",
            "close button",
            "skip button"
        )

        private val REJECT_KEYWORDS = listOf(
            "install",
            "download",
            "play now",
            "get now",
            "learn more",
            "shop now",
            "try now",
            "visit site",
            "open app",
            "adchoices",
            "why this ad",
            "privacy",
            "mute",
            "unmute",
            "volume",
            "sound",
            "report ad",
            "feedback",
            "share"
        )

        private val COUNTDOWN_PHRASE_REGEX = Regex(
            "(reward\s+in\s+\d+|skip\s+in\s+\d+|ad\s+ends\s+in\s+\d+|\d+\s+seconds?\s+(left|remaining))"
        )

        private val PURE_TIMER_REGEX = Regex("^(\d{1,2}\s*s?|\d:\d{2})$")
    }
}
