package com.focuslock.browser

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Calendar
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        // Kept so ResetActivity.kt in this repo continues to compile untouched
        const val EXTRA_JUST_RESET = "extra_just_reset"

        private const val GEMINI_PACKAGE = "com.google.android.apps.bard"
    }

    private lateinit var statusBadge: TextView
    private lateinit var detailsText: TextView
    private lateinit var grantButton: TextView
    private lateinit var refreshButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildTestLayout())
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun buildTestLayout(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            isFillViewport = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(48), dp(24), dp(40))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val title = TextView(this).apply {
            text = "Usage Access Permission Test"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(20)
            }
        }

        statusBadge = TextView(this).apply {
            text = "CHECKING..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(14), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(20)
            }
        }

        detailsText = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(4).toFloat(), 1.0f)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(16).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(24)
            }
        }

        grantButton = createActionButton(
            label = "Open Usage Access Settings",
            bgColor = "#2563EB"
        ) {
            openUsageAccessSettings()
        }

        refreshButton = createActionButton(
            label = "Refresh Status Now",
            bgColor = "#334155"
        ) {
            refreshStatus()
        }

        val note = TextView(this).apply {
            text = "Tip (Android 13+ / Xiaomi): If the Usage Access switch is grayed out, " +
                "open App Info for this app → tap ⋮ (top right) → Allow restricted settings, " +
                "then return here."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16)
            }
        }

        container.addView(title)
        container.addView(statusBadge)
        container.addView(detailsText)
        container.addView(grantButton)
        container.addView(refreshButton)
        container.addView(note)
        scroll.addView(container)

        return scroll
    }

    private fun createActionButton(
        label: String,
        bgColor: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgColor))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun openUsageAccessSettings() {
        try {
            val specificIntent = Intent(
                Settings.ACTION_USAGE_ACCESS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            startActivity(specificIntent)
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Throwable) {
            }
        }
    }

    private fun refreshStatus() {
        val (permGranted, modeLabel) = checkUsagePermission()
        val usageStatsManager =
            getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager

        val now = System.currentTimeMillis()
        val last24hApps = try {
            usageStatsManager
                ?.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY,
                    now - 24L * 60L * 60L * 1000L,
                    now
                )
                ?.filter { it.totalTimeInForeground > 0L }
                ?.map { it.packageName }
                ?.toSet()
                ?.size ?: 0
        } catch (_: Throwable) {
            -1
        }

        val todayTimes = if (usageStatsManager != null && permGranted) {
            queryTodayForegroundMs(usageStatsManager, setOf(packageName, GEMINI_PACKAGE), now)
        } else {
            emptyMap()
        }

        val thisAppMs = todayTimes[packageName] ?: 0L
        val geminiMs = todayTimes[GEMINI_PACKAGE] ?: 0L
        val combinedMs = thisAppMs + geminiMs

        val dataFlowing = permGranted && last24hApps > 0

        when {
            dataFlowing -> {
                setBadge("ACCESS GRANTED • DATA LIVE", "#15803D")
            }
            permGranted && last24hApps == 0 -> {
                setBadge("PERMISSION ON • NO DATA RETURNED", "#B45309")
            }
            else -> {
                setBadge("NO ACCESS • PERMISSION OFF / STRIPPED", "#B91C1C")
            }
        }

        val report = buildString {
            appendLine("AppOps Permission : $modeLabel")
            appendLine("Access Granted    : ${if (permGranted) "YES" else "NO"}")
            appendLine("Apps Seen (24h)   : ${if (last24hApps >= 0) last24hApps else "Error"}")
            appendLine("--------------------------------")
            appendLine("Today's Live Test Readout:")
            appendLine("• This App   : ${formatDuration(thisAppMs)}")
            appendLine("• Gemini App : ${formatDuration(geminiMs)}")
            appendLine("• Combined   : ${formatDuration(combinedMs)}")
            appendLine("--------------------------------")
            append("Package: $packageName")
        }
        detailsText.text = report
    }

    private fun setBadge(text: String, hexColor: String) {
        statusBadge.text = text
        statusBadge.background = GradientDrawable().apply {
            setColor(Color.parseColor(hexColor))
            cornerRadius = dp(14).toFloat()
        }
    }

    private fun checkUsagePermission(): Pair<Boolean, String> {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
        }

        val granted = if (mode == AppOpsManager.MODE_DEFAULT) {
            checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }

        val label = when (mode) {
            AppOpsManager.MODE_ALLOWED -> "MODE_ALLOWED"
            AppOpsManager.MODE_IGNORED -> "MODE_IGNORED"
            AppOpsManager.MODE_ERRORED -> "MODE_ERRORED"
            AppOpsManager.MODE_DEFAULT -> "MODE_DEFAULT"
            else -> "MODE_$mode"
        }

        return Pair(granted, label)
    }

    private fun queryTodayForegroundMs(
        usm: UsageStatsManager,
        targetPackages: Set<String>,
        now: Long
    ): Map<String, Long> {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfDay = cal.timeInMillis

        val totals = mutableMapOf<String, Long>()
        val openSessions = mutableMapOf<String, Long>()

        val events = try {
            usm.queryEvents(startOfDay, now)
        } catch (_: Throwable) {
            return totals
        }

        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName
            val type = event.eventType

            @Suppress("DEPRECATION")
            val isForeground = (type == UsageEvents.Event.MOVE_TO_FOREGROUND)
            @Suppress("DEPRECATION")
            val isBackground = (type == UsageEvents.Event.MOVE_TO_BACKGROUND)
            val isScreenOff = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                type == UsageEvents.Event.SCREEN_NON_INTERACTIVE

            if (isScreenOff) {
                for ((activePkg, startTs) in openSessions) {
                    if (event.timeStamp > startTs) {
                        totals[activePkg] = (totals[activePkg] ?: 0L) + (event.timeStamp - startTs)
                    }
                }
                openSessions.clear()
                continue
            }

            if (pkg !in targetPackages) continue

            if (isForeground) {
                openSessions[pkg] = event.timeStamp
            } else if (isBackground) {
                val startTs = openSessions.remove(pkg)
                if (startTs != null && event.timeStamp > startTs) {
                    totals[pkg] = (totals[pkg] ?: 0L) + (event.timeStamp - startTs)
                }
            }
        }

        // Count the currently open session for this app right now
        val currentStart = openSessions[packageName]
        if (currentStart != null && now > currentStart) {
            totals[packageName] = (totals[packageName] ?: 0L) + (now - currentStart)
        }

        return totals
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return when {
            hours > 0 -> String.format(Locale.US, "%dh %dm %ds", hours, minutes, seconds)
            minutes > 0 -> String.format(Locale.US, "%dm %ds", minutes, seconds)
            else -> String.format(Locale.US, "%ds", seconds)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
