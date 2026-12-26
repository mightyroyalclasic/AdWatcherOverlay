package com.adwatcher.overlay.detector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

class AdCloseDetectorTest {

    private lateinit var detector: AdCloseDetector

    @Before
    fun setUp() {
        detector = AdCloseDetector()
    }

    @Test
    fun waitsWhileAdCountdownIsActive() {
        val snapshot = ScreenSnapshot(
            packageName = "com.example.game",
            windowClassName = "com.google.android.gms.ads.AdActivity",
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            nodes = listOf(
                NodeSnapshot(
                    id = 0,
                    viewIdResourceName = "com.example.game:id/timer",
                    className = "android.widget.TextView",
                    text = "Reward in 8",
                    contentDescription = null,
                    bounds = NodeBounds(880, 60, 1040, 140),
                    isClickable = false,
                    isEnabled = true,
                    isVisibleToUser = true
                ),
                NodeSnapshot(
                    id = 1,
                    viewIdResourceName = "com.example.game:id/close_button",
                    className = "android.widget.ImageButton",
                    text = null,
                    contentDescription = "Close",
                    bounds = NodeBounds(940, 60, 1040, 160),
                    isClickable = true,
                    isEnabled = true,
                    isVisibleToUser = true
                )
            )
        )

        val decision = detector.evaluate(
            snapshot = snapshot,
            nowMs = 10_000L,
            targetPackages = emptySet(),
            aggressiveMode = false,
            autoBackFromStore = true,
            cooldownMs = 1500L
        )

        assertEquals(DecisionType.WAIT_COUNTDOWN, decision.type)
    }

    @Test
    fun tapsCloseButtonWhenAdFinished() {
        val snapshot = ScreenSnapshot(
            packageName = "com.example.game",
            windowClassName = "com.applovin.adview.AppLovinFullscreenActivity",
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            nodes = listOf(
                NodeSnapshot(
                    id = 0,
                    viewIdResourceName = "com.example.game:id/install_btn",
                    className = "android.widget.Button",
                    text = "Install Now",
                    contentDescription = null,
                    bounds = NodeBounds(100, 2100, 980, 2240),
                    isClickable = true,
                    isEnabled = true,
                    isVisibleToUser = true
                ),
                NodeSnapshot(
                    id = 1,
                    viewIdResourceName = "com.example.game:id/al_close_button",
                    className = "android.widget.ImageButton",
                    text = "×",
                    contentDescription = "Close ad",
                    bounds = NodeBounds(940, 70, 1040, 170),
                    isClickable = true,
                    isEnabled = true,
                    isVisibleToUser = true
                )
            )
        )

        val decision = detector.evaluate(
            snapshot = snapshot,
            nowMs = 15_000L,
            targetPackages = emptySet(),
            aggressiveMode = false,
            autoBackFromStore = true,
            cooldownMs = 1500L
        )

        assertEquals(DecisionType.TAP_CLOSE, decision.type)
        assertNotNull(decision.targetNode)
        assertEquals(1, decision.targetNode?.id)
    }

    @Test
    fun rejectsInstallAndAdChoicesButtons() {
        val snapshot = ScreenSnapshot(
            packageName = "com.example.game",
            windowClassName = "com.unity3d.services.ads.adunit.AdUnitActivity",
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            nodes = listOf(
                NodeSnapshot(
                    id = 0,
                    viewIdResourceName = "com.example.game:id/adchoices",
                    className = "android.widget.ImageView",
                    text = null,
                    contentDescription = "AdChoices",
                    bounds = NodeBounds(24, 60, 110, 146),
                    isClickable = true,
                    isEnabled = true,
                    isVisibleToUser = true
                ),
                NodeSnapshot(
                    id = 1,
                    viewIdResourceName = "com.example.game:id/cta",
                    className = "android.widget.Button",
                    text = "Play Now",
                    contentDescription = "Install",
                    bounds = NodeBounds(900, 60, 1050, 150),
                    isClickable = true,
                    isEnabled = true,
                    isVisibleToUser = true
                )
            )
        )

        val decision = detector.evaluate(
            snapshot = snapshot,
            nowMs = 20_000L,
            targetPackages = emptySet(),
            aggressiveMode = false,
            autoBackFromStore = true,
            cooldownMs = 1500L
        )

        assertEquals(DecisionType.NONE, decision.type)
    }

    @Test
    fun bouncesBackFromPlayStoreAfterAd() {
        val adSnapshot = ScreenSnapshot(
            packageName = "com.example.game",
            windowClassName = "com.google.android.gms.ads.AdActivity",
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            nodes = emptyList()
        )
        detector.evaluate(
            snapshot = adSnapshot,
            nowMs = 30_000L,
            targetPackages = emptySet(),
            aggressiveMode = false,
            autoBackFromStore = true,
            cooldownMs = 1500L
        )

        val storeSnapshot = ScreenSnapshot(
            packageName = "com.android.vending",
            windowClassName = "com.google.android.finsky.activities.MainActivity",
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            nodes = emptyList()
        )
        val decision = detector.evaluate(
            snapshot = storeSnapshot,
            nowMs = 32_000L,
            targetPackages = emptySet(),
            aggressiveMode = false,
            autoBackFromStore = true,
            cooldownMs = 1500L
        )

        assertEquals(DecisionType.PRESS_BACK_FROM_STORE, decision.type)
    }

    @Test
    fun respectsGameAllowlistAndCooldown() {
        val snapshot = ScreenSnapshot(
            packageName = "com.other.app",
            windowClassName = "com.google.android.gms.ads.AdActivity",
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            nodes = listOf(
                NodeSnapshot(
                    id = 0,
                    viewIdResourceName = "close_button",
                    className = "android.widget.ImageButton",
                    text = "X",
                    contentDescription = "Close",
                    bounds = NodeBounds(940, 60, 1040, 160),
                    isClickable = true,
                    isEnabled = true,
                    isVisibleToUser = true
                )
            )
        )

        val blocked = detector.evaluate(
            snapshot = snapshot,
            nowMs = 40_000L,
            targetPackages = setOf("com.my.favorite.game"),
            aggressiveMode = false,
            autoBackFromStore = true,
            cooldownMs = 1500L
        )
        assertEquals(DecisionType.NONE, blocked.type)
    }
}
