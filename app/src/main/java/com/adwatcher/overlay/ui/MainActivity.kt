package com.adwatcher.overlay.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.adwatcher.overlay.R
import com.adwatcher.overlay.data.WatcherPrefs
import com.adwatcher.overlay.data.WatcherStateBus
import com.adwatcher.overlay.databinding.ActivityMainBinding
import com.adwatcher.overlay.service.AdWatcherAccessibilityService
import com.adwatcher.overlay.service.OverlayControllerService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: WatcherPrefs

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Overlay works either way; notification improves foreground reliability */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = WatcherPrefs(this)
        setupControls()
        observeState()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionBadges()
        refreshTargetGamesSummary()
    }

    private fun setupControls() {
        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnGrantAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnToggleOverlay.setOnClickListener {
            if (WatcherStateBus.state.value.overlayRunning) {
                stopOverlayService()
            } else {
                startOverlayService()
            }
        }

        binding.btnSelectGames.setOnClickListener {
            showTargetGamePickerDialog()
        }

        binding.switchAutoBackStore.isChecked = prefs.autoBackFromStore
        binding.switchAutoBackStore.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoBackFromStore = isChecked
            WatcherStateBus.setAutoBackFromStore(isChecked)
        }

        binding.switchAggressiveMode.isChecked = prefs.aggressiveMode
        binding.switchAggressiveMode.setOnCheckedChangeListener { _, isChecked ->
            prefs.aggressiveMode = isChecked
            WatcherStateBus.setAggressiveMode(isChecked)
        }

        val initialStep = ((prefs.tapCooldownMs - 1000L) / 500L).toInt().coerceIn(0, 8)
        binding.seekCooldown.progress = initialStep
        updateCooldownLabel(prefs.tapCooldownMs)
        binding.seekCooldown.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = 1000L + (progress * 500L)
                prefs.tapCooldownMs = ms
                updateCooldownLabel(ms)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun observeState() {
        lifecycleScope.launch {
            WatcherStateBus.state.collectLatest { state ->
                binding.btnToggleOverlay.text = getString(
                    if (state.overlayRunning) R.string.btn_stop_overlay else R.string.btn_launch_overlay
                )
                binding.switchAutoBackStore.isChecked = state.autoBackFromStore
                binding.switchAggressiveMode.isChecked = state.aggressiveMode
                binding.tvSessionStats.text =
                    "Live Status: ${state.phase.name} • Ads Closed: ${state.adsClosedCount}"
                binding.tvEventLog.text = if (state.recentLogs.isEmpty()) {
                    "No events yet. Start the overlay, then open your game."
                } else {
                    state.recentLogs.joinToString("\n")
                }
            }
        }
    }

    private fun startOverlayService() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Please grant Display Over Other Apps first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val intent = Intent(this, OverlayControllerService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopOverlayService() {
        val intent = Intent(this, OverlayControllerService::class.java).apply {
            action = OverlayControllerService.ACTION_STOP
        }
        startService(intent)
    }

    private fun refreshPermissionBadges() {
        val overlayGranted = Settings.canDrawOverlays(this)
        binding.tvOverlayPermStatus.text = getString(
            if (overlayGranted) R.string.status_granted else R.string.status_missing
        )
        binding.tvOverlayPermStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (overlayGranted) R.color.accent_green else R.color.accent_amber
            )
        )

        val accessibilityGranted = isAccessibilityServiceEnabled()
        binding.tvAccessibilityStatus.text = getString(
            if (accessibilityGranted) R.string.status_granted else R.string.status_missing
        )
        binding.tvAccessibilityStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (accessibilityGranted) R.color.accent_green else R.color.accent_amber
            )
        )
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val expectedClass = AdWatcherAccessibilityService::class.java.name
        return enabled.any {
            it.resolveInfo.serviceInfo.packageName == packageName &&
                it.resolveInfo.serviceInfo.name == expectedClass
        }
    }

    private fun showTargetGamePickerDialog() {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
            .map { info ->
                val pkg = info.activityInfo.packageName
                val label = info.loadLabel(packageManager).toString()
                label to pkg
            }
            .filter { it.second != packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }

        if (resolved.isEmpty()) {
            Toast.makeText(this, "No launchable apps found.", Toast.LENGTH_SHORT).show()
            return
        }

        val currentSelection = prefs.targetPackages.toMutableSet()
        val labels = resolved.map { it.first }.toTypedArray()
        val checked = BooleanArray(resolved.size) { index ->
            resolved[index].second in currentSelection
        }

        AlertDialog.Builder(this)
            .setTitle("Select Target Games (Empty = All)")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val pkg = resolved[which].second
                if (isChecked) currentSelection.add(pkg) else currentSelection.remove(pkg)
            }
            .setNeutralButton("Clear (All Apps)") { _, _ ->
                prefs.targetPackages = emptySet()
                refreshTargetGamesSummary()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                prefs.targetPackages = currentSelection
                refreshTargetGamesSummary()
            }
            .show()
    }

    private fun refreshTargetGamesSummary() {
        val count = prefs.targetPackages.size
        binding.tvSelectedGamesSummary.text = if (count == 0) {
            "Target scope: All games and apps"
        } else {
            "Target scope: $count selected game(s)"
        }
    }

    private fun updateCooldownLabel(ms: Long) {
        val seconds = ms / 1000.0
        binding.tvCooldownLabel.text = String.format("Tap cooldown: %.1fs", seconds)
    }
}
