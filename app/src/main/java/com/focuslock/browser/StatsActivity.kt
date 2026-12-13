package com.focuslock.browser

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.TreeMap

/**
 * Hidden Study Stats Dashboard.
 * Accessible ONLY by opening/sharing your study_history.json file (or via the one-time
 * Setup Stats pill before an auto-sync file is linked). Contains zero browser access.
 */
class StatsActivity : AppCompatActivity() {

    private enum class ChartPeriod { DAILY, WEEKLY, MONTHLY, YEARLY }

    private var currentPeriod: ChartPeriod = ChartPeriod.DAILY
    private var currentDays: TreeMap<String, DailyStudyRecord> = TreeMap()
    private var incomingFileUri: Uri? = null

    private lateinit var syncStatusSubtitle: TextView
    private lateinit var setupCard: LinearLayout
    private lateinit var permissionButton: TextView
    private lateinit var linkSetupRow: LinearLayout

    private lateinit var todayTotalValue: TextView
    private lateinit var todayBreakdownText: TextView

    private lateinit var weekStatValue: TextView
    private lateinit var weekStatSub: TextView
    private lateinit var monthStatValue: TextView
    private lateinit var monthStatSub: TextView
    private lateinit var allTimeStatValue: TextView
    private lateinit var allTimeStatSub: TextView
    private lateinit var streakStatValue: TextView
    private lateinit var streakStatSub: TextView

    private lateinit var tabDaily: TextView
    private lateinit var tabWeekly: TextView
    private lateinit var tabMonthly: TextView
    private lateinit var tabYearly: TextView
    private lateinit var chartTitleText: TextView
    private lateinit var barChartView: StudyBarChartView
    private lateinit var breakdownListContainer: LinearLayout

    private val createAutoSyncLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            if (StudyHistoryManager.linkAutoSyncFile(this, uri)) {
                toast("Auto-sync file created & linked!")
                reloadStatsAsync()
            } else {
                toast("Could not link selected file")
            }
        }
    }

    private val linkExistingLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            if (StudyHistoryManager.linkAutoSyncFile(this, uri)) {
                toast("Existing study history linked!")
                reloadStatsAsync()
            } else {
                toast("Could not link selected file")
            }
        }
    }

    private val importMergeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            incomingFileUri = uri
            toast("Merging backup file...")
            reloadStatsAsync()
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val snapshot = TreeMap(currentDays)
            Thread {
                val ok = StudyHistoryManager.writeHistoryToUri(this, uri, snapshot)
                runOnUiThread {
                    toast(if (ok) "Backup file saved!" else "Failed to save backup file")
                }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Show clean system bars on the Stats Dashboard
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())

        incomingFileUri = extractIncomingUri(intent)
        setContentView(buildDashboardLayout())
        updateTabStyles()
        reloadStatsAsync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextUri = extractIncomingUri(intent)
        if (nextUri != null) {
            incomingFileUri = nextUri
        }
        reloadStatsAsync()
    }

    override fun onResume() {
        super.onResume()
        reloadStatsAsync()
    }

    private fun extractIncomingUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
    }

    private fun buildDashboardLayout(): ScrollView {
        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
            isFillViewport = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                dp(18) + bars.left,
                dp(16) + bars.top,
                dp(18) + bars.right,
                dp(28) + bars.bottom
            )
            insets
        }

        // Top Header Bar
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleView = TextView(this).apply {
            text = "Study Analytics"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        syncStatusSubtitle = TextView(this).apply {
            text = "Syncing study history..."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(2), 0, 0)
        }

        titleCol.addView(titleView)
        titleCol.addView(syncStatusSubtitle)

        val refreshBtn = TextView(this).apply {
            text = "↻ Refresh"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = pillBg("#1E293B", 18f)
            setOnClickListener { reloadStatsAsync() }
        }

        headerRow.addView(titleCol)
        headerRow.addView(refreshBtn)
        root.addView(headerRow)

        // Setup Card (only shown when Usage Access is OFF or Auto-Sync file is not linked yet)
        setupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = cardBg("#1E293B", "#38BDF8")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }

        val setupTitle = TextView(this).apply {
            text = "One-Time Multi-Year Setup"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        }

        val setupDesc = TextView(this).apply {
            text = "Create or link a single study_history.json file in Documents/Downloads. " +
                "The browser will silently update it in the background (even after Reset Footprint). " +
                "To view stats later, just open or Share that file to Study Stats."
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, 0, 0, dp(12))
        }

        permissionButton = createActionButton("1. Grant Usage Access Permission", "#DC2626") {
            openUsageAccessSettings()
        }

        linkSetupRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val createFileBtn = createActionButton("Create New History File", "#2563EB") {
            createAutoSyncLauncher.launch("study_history.json")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(6) }
        }

        val linkOldBtn = createActionButton("Link Existing File", "#0F766E") {
            linkExistingLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(6) }
        }

        linkSetupRow.addView(createFileBtn)
        linkSetupRow.addView(linkOldBtn)

        setupCard.addView(setupTitle)
        setupCard.addView(setupDesc)
        setupCard.addView(permissionButton)
        setupCard.addView(linkSetupRow)
        root.addView(setupCard)

        // Hero Card: Today's Study Time
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = cardBg("#13203A", "#1E3A5F")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        val todayLabel = TextView(this).apply {
            text = "TODAY'S STUDY TIME"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        todayTotalValue = TextView(this).apply {
            text = "0m"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 36f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(6))
        }

        todayBreakdownText = TextView(this).apply {
            text = "StudyParcham: 0m   •   Gemini / Google: 0m"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        heroCard.addView(todayLabel)
        heroCard.addView(todayTotalValue)
        heroCard.addView(todayBreakdownText)
        root.addView(heroCard)

        // 2x2 Summary Stat Cards
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val (weekCard, wVal, wSub) = buildSmallStatCard("THIS WEEK (7D)", "#38BDF8")
        weekStatValue = wVal
        weekStatSub = wSub
        val (monthCard, mVal, mSub) = buildSmallStatCard("THIS MONTH (30D)", "#A78BFA")
        monthStatValue = mVal
        monthStatSub = mSub
        row1.addView(weekCard.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(5) }
        })
        row1.addView(monthCard.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(5) }
        })
        root.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        val (allCard, aVal, aSub) = buildSmallStatCard("ALL-TIME TOTAL", "#34D399")
        allTimeStatValue = aVal
        allTimeStatSub = aSub
        val (streakCard, sVal, sSub) = buildSmallStatCard("STREAK & RECORD", "#FBBF24")
        streakStatValue = sVal
        streakStatSub = sSub
        row2.addView(allCard.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = dp(5) }
        })
        row2.addView(streakCard.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(5) }
        })
        root.addView(row2)

        // Graph Card
        val chartCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = cardBg("#111C30", "#1E293B")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }

        // Period Selector Tabs
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = pillBg("#0B1120", 14f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        tabDaily = createTabButton("Daily") { selectPeriod(ChartPeriod.DAILY) }
        tabWeekly = createTabButton("Weekly") { selectPeriod(ChartPeriod.WEEKLY) }
        tabMonthly = createTabButton("Monthly") { selectPeriod(ChartPeriod.MONTHLY) }
        tabYearly = createTabButton("Yearly") { selectPeriod(ChartPeriod.YEARLY) }

        tabsRow.addView(tabDaily)
        tabsRow.addView(tabWeekly)
        tabsRow.addView(tabMonthly)
        tabsRow.addView(tabYearly)

        chartTitleText = TextView(this).apply {
            text = "Last 14 Days"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(4))
        }

        val legendText = TextView(this).apply {
            text = "■ StudyParcham (Cyan)     ■ Gemini / Google (Purple)"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, 0, 0, dp(8))
        }

        barChartView = StudyBarChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(230)
            )
        }

        chartCard.addView(tabsRow)
        chartCard.addView(chartTitleText)
        chartCard.addView(legendText)
        chartCard.addView(barChartView)
        root.addView(chartCard)

        // Detailed Breakdown Card
        val logCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = cardBg("#111C30", "#1E293B")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }

        val logHeader = TextView(this).apply {
            text = "Detailed Breakdown"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        }

        breakdownListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        logCard.addView(logHeader)
        logCard.addView(breakdownListContainer)
        root.addView(logCard)

        // Backup & File Management Card
        val fileCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = cardBg("#111C30", "#1E293B")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val fileHeader = TextView(this).apply {
            text = "Backup & History File Controls"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        }

        val exportBtn = createActionButton("Generate & Export Backup Copy (.json)", "#2563EB") {
            val todayStr = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
            exportBackupLauncher.launch("StudyHistory_Backup_$todayStr.json")
        }

        val relinkBtn = createActionButton("Change / Relink Auto-Sync File", "#334155") {
            linkExistingLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        val importBtn = createActionButton("Import & Merge Another Backup File", "#334155") {
            importMergeLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        fileCard.addView(fileHeader)
        fileCard.addView(exportBtn)
        fileCard.addView(relinkBtn)
        fileCard.addView(importBtn)
        root.addView(fileCard)

        scrollView.addView(root)
        return scrollView
    }

    private fun buildSmallStatCard(
        title: String,
        accentHex: String
    ): Triple<LinearLayout, TextView, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = cardBg("#111C30", "#1E293B")
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(accentHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val valTv = TextView(this).apply {
            text = "0m"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        val subTv = TextView(this).apply {
            text = "—"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        card.addView(titleTv)
        card.addView(valTv)
        card.addView(subTv)
        return Triple(card, valTv, subTv)
    }

    private fun createTabButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
    }

    private fun createActionButton(label: String, bgColor: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = pillBg(bgColor, 12f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun selectPeriod(period: ChartPeriod) {
        currentPeriod = period
        updateTabStyles()
        renderChartAndBreakdown()
    }

    private fun updateTabStyles() {
        val pairs = listOf(
            tabDaily to ChartPeriod.DAILY,
            tabWeekly to ChartPeriod.WEEKLY,
            tabMonthly to ChartPeriod.MONTHLY,
            tabYearly to ChartPeriod.YEARLY
        )
        for ((tv, period) in pairs) {
            val active = (period == currentPeriod)
            tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
            tv.background = if (active) pillBg("#2563EB", 10f) else null
        }
    }

    private fun openUsageAccessSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))
            )
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Throwable) {
            }
        }
    }

    private fun reloadStatsAsync() {
        val extraUri = incomingFileUri
        Thread {
            val result = StudyHistoryManager.syncAndLoad(applicationContext, extraUri)
            runOnUiThread {
                currentDays = result.days
                renderAll(result)
            }
        }.start()
    }

    private fun renderAll(result: SyncResult) {
        val needsPerm = !result.usageAccessGranted
        val needsFile = result.linkedUri == null

        setupCard.visibility = if (needsPerm || needsFile) View.VISIBLE else View.GONE
        permissionButton.visibility = if (needsPerm) View.VISIBLE else View.GONE
        linkSetupRow.visibility = if (needsFile) View.VISIBLE else View.GONE

        syncStatusSubtitle.text = when {
            needsPerm -> "Usage Access OFF — grant permission below"
            needsFile -> "Live data only • Link a file for multi-year auto-sync"
            result.savedToLinkedFile -> "Auto-Sync Active • ${result.linkedFileName ?: "study_history.json"}"
            else -> "Linked file unavailable • Relink below"
        }
        syncStatusSubtitle.setTextColor(
            Color.parseColor(
                when {
                    needsPerm -> "#F87171"
                    needsFile || !result.savedToLinkedFile -> "#FBBF24"
                    else -> "#34D399"
                }
            )
        )

        val today = LocalDate.now()
        val todayKey = today.format(DateTimeFormatter.ISO_LOCAL_DATE)
        val todayRec = currentDays[todayKey] ?: DailyStudyRecord()

        todayTotalValue.text = StudyHistoryManager.formatDuration(todayRec.totalMs)
        todayBreakdownText.text =
            "StudyParcham: ${StudyHistoryManager.formatDuration(todayRec.studyMs)}   •   " +
                "Gemini / Google: ${StudyHistoryManager.formatDuration(todayRec.geminiMs)}"

        // 7-Day & 30-Day Totals
        var weekMs = 0L
        for (i in 0 until 7) {
            val k = today.minusDays(i.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
            weekMs += currentDays[k]?.totalMs ?: 0L
        }
        weekStatValue.text = StudyHistoryManager.formatDuration(weekMs)
        weekStatSub.text = "Avg ${StudyHistoryManager.formatDuration(weekMs / 7L)}/day"

        var monthMs = 0L
        for (i in 0 until 30) {
            val k = today.minusDays(i.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
            monthMs += currentDays[k]?.totalMs ?: 0L
        }
        monthStatValue.text = StudyHistoryManager.formatDuration(monthMs)
        monthStatSub.text = "Avg ${StudyHistoryManager.formatDuration(monthMs / 30L)}/day"

        // All-Time Total, Active Days, Best Day, and Current Streak
        var allTimeMs = 0L
        var activeDays = 0
        var bestDayMs = 0L
        var bestDayKey: String? = null

        for ((dateKey, rec) in currentDays) {
            if (rec.totalMs > 0L) {
                allTimeMs += rec.totalMs
                activeDays++
                if (rec.totalMs > bestDayMs) {
                    bestDayMs = rec.totalMs
                    bestDayKey = dateKey
                }
            }
        }

        val allTimeAvg = if (activeDays > 0) allTimeMs / activeDays else 0L
        allTimeStatValue.text = StudyHistoryManager.formatDuration(allTimeMs)
        allTimeStatSub.text = "$activeDays active days • Avg ${StudyHistoryManager.formatDuration(allTimeAvg)}"

        val streakDays = computeCurrentStreak(today)
        streakStatValue.text = "$streakDays ${if (streakDays == 1) "day" else "days"}"
        streakStatSub.text = if (bestDayKey != null) {
            val shortBest = try {
                LocalDate.parse(bestDayKey).format(DateTimeFormatter.ofPattern("d MMM", Locale.US))
            } catch (_: Throwable) {
                bestDayKey
            }
            "Best: ${StudyHistoryManager.formatDuration(bestDayMs)} ($shortBest)"
        } else {
            "Best: 0m"
        }

        renderChartAndBreakdown()
    }

    private fun computeCurrentStreak(today: LocalDate): Int {
        // Count consecutive days with >= 5 minutes of study time (starting from today, or yesterday if today not started yet)
        val minStreakMs = 5L * 60_000L
        var cursor = today
        val todayMs = currentDays[today.format(DateTimeFormatter.ISO_LOCAL_DATE)]?.totalMs ?: 0L
        if (todayMs < minStreakMs) {
            cursor = today.minusDays(1)
        }
        var streak = 0
        while (true) {
            val key = cursor.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val ms = currentDays[key]?.totalMs ?: 0L
            if (ms >= minStreakMs) {
                streak++
                cursor = cursor.minusDays(1)
            } else {
                break
            }
        }
        return streak
    }

    private fun renderChartAndBreakdown() {
        val today = LocalDate.now()
        val chartItems = mutableListOf<ChartBarItem>()
        val detailRows = mutableListOf<Triple<String, DailyStudyRecord, Boolean>>()

        when (currentPeriod) {
            ChartPeriod.DAILY -> {
                chartTitleText.text = "Daily Study Time (Last 14 Days)"
                val shortFmt = DateTimeFormatter.ofPattern("d/M", Locale.US)
                val fullFmt = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.US)
                for (i in 13 downTo 0) {
                    val d = today.minusDays(i.toLong())
                    val key = d.format(DateTimeFormatter.ISO_LOCAL_DATE)
                    val rec = currentDays[key] ?: DailyStudyRecord()
                    chartItems.add(ChartBarItem(d.format(shortFmt), rec.studyMs, rec.geminiMs))
                }
                for (i in 0..13) {
                    val d = today.minusDays(i.toLong())
                    val key = d.format(DateTimeFormatter.ISO_LOCAL_DATE)
                    val rec = currentDays[key] ?: DailyStudyRecord()
                    val label = if (i == 0) "Today (${d.format(shortFmt)})" else d.format(fullFmt)
                    detailRows.add(Triple(label, rec, i == 0))
                }
            }

            ChartPeriod.WEEKLY -> {
                chartTitleText.text = "Weekly Study Time (Last 12 Weeks)"
                val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val fmt = DateTimeFormatter.ofPattern("d MMM", Locale.US)

                val weekData = mutableListOf<Pair<LocalDate, DailyStudyRecord>>()
                for (w in 11 downTo 0) {
                    val monday = thisMonday.minusWeeks(w.toLong())
                    var s = 0L
                    var g = 0L
                    for (d in 0 until 7) {
                        val key = monday.plusDays(d.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
                        val rec = currentDays[key]
                        if (rec != null) {
                            s += rec.studyMs
                            g += rec.geminiMs
                        }
                    }
                    val rec = DailyStudyRecord(s, g)
                    weekData.add(monday to rec)
                    chartItems.add(ChartBarItem(monday.format(fmt), s, g))
                }
                for ((monday, rec) in weekData.reversed()) {
                    val sunday = monday.plusDays(6)
                    val isCurrent = (monday == thisMonday)
                    val label = "${monday.format(fmt)} – ${sunday.format(fmt)}"
                    detailRows.add(Triple(label, rec, isCurrent))
                }
            }

            ChartPeriod.MONTHLY -> {
                chartTitleText.text = "Monthly Study Time (Last 12 Months)"
                val thisMonth = YearMonth.from(today)
                val shortFmt = DateTimeFormatter.ofPattern("MMM", Locale.US)
                val fullFmt = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

                val monthBuckets = mutableMapOf<YearMonth, Pair<Long, Long>>()
                for ((dateKey, rec) in currentDays) {
                    try {
                        val ym = YearMonth.from(LocalDate.parse(dateKey))
                        val prev = monthBuckets[ym] ?: (0L to 0L)
                        monthBuckets[ym] = (prev.first + rec.studyMs) to (prev.second + rec.geminiMs)
                    } catch (_: Throwable) {
                    }
                }

                val monthList = mutableListOf<Pair<YearMonth, DailyStudyRecord>>()
                for (m in 11 downTo 0) {
                    val ym = thisMonth.minusMonths(m.toLong())
                    val pair = monthBuckets[ym] ?: (0L to 0L)
                    val rec = DailyStudyRecord(pair.first, pair.second)
                    monthList.add(ym to rec)
                    chartItems.add(ChartBarItem(ym.format(shortFmt), rec.studyMs, rec.geminiMs))
                }
                for ((ym, rec) in monthList.reversed()) {
                    detailRows.add(Triple(ym.format(fullFmt), rec, ym == thisMonth))
                }
            }

            ChartPeriod.YEARLY -> {
                chartTitleText.text = "Yearly Study Time (All Recorded Years)"
                val yearBuckets = TreeMap<Int, Pair<Long, Long>>()
                yearBuckets[today.year] = (0L to 0L)

                for ((dateKey, rec) in currentDays) {
                    try {
                        val y = LocalDate.parse(dateKey).year
                        val prev = yearBuckets[y] ?: (0L to 0L)
                        yearBuckets[y] = (prev.first + rec.studyMs) to (prev.second + rec.geminiMs)
                    } catch (_: Throwable) {
                    }
                }

                for ((year, pair) in yearBuckets) {
                    chartItems.add(ChartBarItem(year.toString(), pair.first, pair.second))
                }
                for (year in yearBuckets.keys.reversed()) {
                    val pair = yearBuckets[year] ?: (0L to 0L)
                    detailRows.add(
                        Triple(
                            year.toString(),
                            DailyStudyRecord(pair.first, pair.second),
                            year == today.year
                        )
                    )
                }
            }
        }

        barChartView.setData(chartItems)
        renderBreakdownRows(detailRows)
    }

    private fun renderBreakdownRows(rows: List<Triple<String, DailyStudyRecord, Boolean>>) {
        breakdownListContainer.removeAllViews()
        for ((index, row) in rows.withIndex()) {
            val (label, rec, isHighlight) = row
            val itemView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                if (isHighlight) {
                    background = pillBg("#1E293B", 10f)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index > 0) topMargin = dp(4)
                }
            }

            val leftCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val titleTv = TextView(this).apply {
                text = label
                setTextColor(if (isHighlight) Color.WHITE else Color.parseColor("#E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(
                    Typeface.SANS_SERIF,
                    if (isHighlight) Typeface.BOLD else Typeface.NORMAL
                )
            }

            val subTv = TextView(this).apply {
                text = "Study: ${StudyHistoryManager.formatDuration(rec.studyMs)}  •  " +
                    "Gemini: ${StudyHistoryManager.formatDuration(rec.geminiMs)}"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }

            leftCol.addView(titleTv)
            leftCol.addView(subTv)

            val totalTv = TextView(this).apply {
                text = StudyHistoryManager.formatDuration(rec.totalMs)
                setTextColor(
                    if (rec.totalMs > 0L) Color.parseColor("#38BDF8") else Color.parseColor("#64748B")
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }

            itemView.addView(leftCol)
            itemView.addView(totalTv)
            breakdownListContainer.addView(itemView)
        }
    }

    private fun cardBg(fillHex: String, strokeHex: String): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(1), Color.parseColor(strokeHex))
            cornerRadius = dp(16).toFloat()
        }
    }

    private fun pillBg(fillHex: String, radiusDp: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp.toInt()).toFloat()
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
