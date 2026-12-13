package com.focuslock.browser

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicLong

data class DailyStudyRecord(
    val studyMs: Long = 0L,
    val geminiMs: Long = 0L
) {
    val totalMs: Long
        get() = studyMs + geminiMs
}

data class SyncResult(
    val days: TreeMap<String, DailyStudyRecord>,
    val linkedUri: Uri?,
    val linkedFileName: String?,
    val usageAccessGranted: Boolean,
    val savedToLinkedFile: Boolean
)

/**
 * Manages multi-year study history using:
 * 1. Android UsageStatsManager (captures this app + Google/Gemini app daily foreground time).
 * 2. Android Storage Access Framework (SAF) persisted URI permissions, stored by the OS
 *    outside internal app storage so it survives Reset Footprint and Family Link seamlessly.
 */
object StudyHistoryManager {

    private const val MAX_DAY_MS: Long = 24L * 60L * 60L * 1000L
    private const val MAX_STALE_SESSION_MS: Long = 4L * 60L * 60L * 1000L
    private const val MAX_OPEN_EXTERNAL_MS: Long = 2L * 60L * 60L * 1000L
    private const val SYNC_THROTTLE_MS: Long = 30_000L

    private val GEMINI_PACKAGES: Set<String> = setOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard"
    )

    private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val lastBackgroundSyncMs = AtomicLong(0L)
    private val fileLock = Any()

    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }

        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    /**
     * Returns the OS-persisted SAF URI for the user's single auto-updating study history file.
     * Because Android stores this in system settings (outside /data/data), it survives Reset Footprint.
     */
    fun getLinkedFileUri(context: Context): Uri? {
        return try {
            context.contentResolver.persistedUriPermissions
                .firstOrNull { it.isReadPermission && it.isWritePermission }
                ?.uri
        } catch (_: Throwable) {
            null
        }
    }

    fun hasValidLinkedFile(context: Context): Boolean {
        val uri = getLinkedFileUri(context) ?: return false
        return try {
            context.contentResolver.openInputStream(uri)?.use { true } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Saves a new SAF file URI as the single active auto-sync file and releases older links.
     */
    fun linkAutoSyncFile(context: Context, uri: Uri): Boolean {
        return try {
            val resolver = context.contentResolver
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION

            resolver.takePersistableUriPermission(uri, flags)

            // Release any previously linked URIs so only one auto-sync file stays active
            resolver.persistedUriPermissions.forEach { perm ->
                if (perm.uri != uri) {
                    try {
                        resolver.releasePersistableUriPermission(perm.uri, flags)
                    } catch (_: Throwable) {
                    }
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun getDisplayFileName(context: Context, uri: Uri?): String? {
        if (uri == null) return null
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            } ?: uri.lastPathSegment
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }

    /**
     * Quiet background sync triggered from MainActivity (throttled to avoid extra work).
     */
    fun syncInBackground(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val prev = lastBackgroundSyncMs.get()
        if (!force && (now - prev) < SYNC_THROTTLE_MS) return
        if (!lastBackgroundSyncMs.compareAndSet(prev, now)) return

        val appCtx = context.applicationContext
        Thread {
            try {
                if (getLinkedFileUri(appCtx) != null && hasUsageAccess(appCtx)) {
                    syncAndLoad(appCtx, extraSourceUri = null)
                }
            } catch (_: Throwable) {
            }
        }.start()
    }

    /**
     * Reads saved history from the linked auto-sync file + optional opened/imported file URI,
     * merges in the latest 14 days of live Android UsageStats, and saves the combined history
     * back to the linked auto-sync file.
     */
    fun syncAndLoad(context: Context, extraSourceUri: Uri? = null): SyncResult {
        synchronized(fileLock) {
            val linkedUri = getLinkedFileUri(context)
            val usageGranted = hasUsageAccess(context)

            var merged = TreeMap<String, DailyStudyRecord>()

            if (linkedUri != null) {
                val fromLinked = readHistoryFromUri(context, linkedUri)
                merged = mergeMaps(merged, fromLinked)
            }

            if (extraSourceUri != null && extraSourceUri != linkedUri) {
                val fromExtra = readHistoryFromUri(context, extraSourceUri)
                merged = mergeMaps(merged, fromExtra)
            }

            if (usageGranted) {
                val liveRecent = queryRecentDailyUsage(context)
                merged = mergeMaps(merged, liveRecent)
            }

            val saved = if (linkedUri != null) {
                writeHistoryToUri(context, linkedUri, merged)
            } else {
                false
            }

            return SyncResult(
                days = merged,
                linkedUri = linkedUri,
                linkedFileName = getDisplayFileName(context, linkedUri),
                usageAccessGranted = usageGranted,
                savedToLinkedFile = saved
            )
        }
    }

    fun readHistoryFromUri(context: Context, uri: Uri): TreeMap<String, DailyStudyRecord> {
        val result = TreeMap<String, DailyStudyRecord>()
        return try {
            val rawText = context.contentResolver.openInputStream(uri)?.use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
            }?.trim().orEmpty()

            if (rawText.isEmpty()) return result

            val root = JSONObject(rawText)
            val daysObj = root.optJSONObject("days") ?: return result
            val keys = daysObj.keys()
            while (keys.hasNext()) {
                val dateKey = keys.next()
                if (!isValidIsoDate(dateKey)) continue
                val entry = daysObj.optJSONObject(dateKey) ?: continue
                val studyMs = entry.optLong("studyMs", 0L).coerceIn(0L, MAX_DAY_MS)
                val geminiMs = entry.optLong("geminiMs", 0L).coerceIn(0L, MAX_DAY_MS)
                if (studyMs > 0L || geminiMs > 0L) {
                    result[dateKey] = DailyStudyRecord(studyMs, geminiMs)
                }
            }
            result
        } catch (_: Throwable) {
            result
        }
    }

    fun writeHistoryToUri(
        context: Context,
        uri: Uri,
        days: Map<String, DailyStudyRecord>
    ): Boolean {
        val jsonPayload = serializeHistory(days).toByteArray(Charsets.UTF_8)
        return try {
            // "wt" truncates the file cleanly before writing so old trailing bytes never corrupt JSON
            val stream = try {
                context.contentResolver.openOutputStream(uri, "wt")
            } catch (_: Throwable) {
                context.contentResolver.openOutputStream(uri, "w")
            } ?: return false

            stream.use { out ->
                out.write(jsonPayload)
                out.flush()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun serializeHistory(days: Map<String, DailyStudyRecord>): String {
        val sortedDays = TreeMap(days)
        val daysJson = JSONObject()
        for ((dateKey, rec) in sortedDays) {
            if (rec.totalMs <= 0L) continue
            val item = JSONObject().apply {
                put("studyMs", rec.studyMs)
                put("geminiMs", rec.geminiMs)
            }
            daysJson.put(dateKey, item)
        }

        return JSONObject().apply {
            put("version", 1)
            put("app", "FocusLockStudyHistory")
            put("updatedAt", System.currentTimeMillis())
            put("days", daysJson)
        }.toString(2)
    }

    fun mergeMaps(
        first: Map<String, DailyStudyRecord>,
        second: Map<String, DailyStudyRecord>
    ): TreeMap<String, DailyStudyRecord> {
        val merged = TreeMap<String, DailyStudyRecord>()
        val allDates = HashSet<String>(first.size + second.size)
        allDates.addAll(first.keys)
        allDates.addAll(second.keys)

        for (dateKey in allDates) {
            val a = first[dateKey] ?: DailyStudyRecord()
            val b = second[dateKey] ?: DailyStudyRecord()
            val studyMs = maxOf(a.studyMs, b.studyMs).coerceIn(0L, MAX_DAY_MS)
            val geminiMs = maxOf(a.geminiMs, b.geminiMs).coerceIn(0L, MAX_DAY_MS)
            if (studyMs > 0L || geminiMs > 0L) {
                merged[dateKey] = DailyStudyRecord(studyMs, geminiMs)
            }
        }
        return merged
    }

    /**
     * Queries exact foreground sessions across the last 14 days via UsageEvents,
     * splitting midnight-crossing sessions cleanly per local calendar day.
     */
    private fun queryRecentDailyUsage(context: Context): TreeMap<String, DailyStudyRecord> {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return TreeMap()

        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val startDate = today.minusDays(13)
        val startMs = startDate.atStartOfDay(zone).toInstant().toEpochMilli()

        val selfPackage = context.packageName
        val trackedPackages = HashSet<String>().apply {
            add(selfPackage)
            addAll(GEMINI_PACKAGES)
        }

        val studyTotals = mutableMapOf<String, Long>()
        val geminiTotals = mutableMapOf<String, Long>()
        val openSessions = mutableMapOf<String, Long>()

        var earliestEventMs = Long.MAX_VALUE

        val events = try {
            usm.queryEvents(startMs, nowMs)
        } catch (_: Throwable) {
            null
        }

        if (events != null) {
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val ts = event.timeStamp
                if (ts < earliestEventMs) earliestEventMs = ts

                val pkg = event.packageName
                val type = event.eventType

                // 1 = MOVE_TO_FOREGROUND / ACTIVITY_RESUMED
                // 2 = MOVE_TO_BACKGROUND / ACTIVITY_PAUSED
                // 23 = ACTIVITY_STOPPED
                // 16 = SCREEN_NON_INTERACTIVE, 17 = KEYGUARD_SHOWN, 26 = DEVICE_SHUTDOWN
                val isScreenOrDeviceStop = (type == 16 || type == 17 || type == 26)
                if (isScreenOrDeviceStop) {
                    for ((activePkg, sessionStart) in openSessions) {
                        if (ts > sessionStart && (ts - sessionStart) <= MAX_STALE_SESSION_MS) {
                            addSplitDuration(
                                targetMap = if (activePkg == selfPackage) studyTotals else geminiTotals,
                                startMs = sessionStart,
                                endMs = ts,
                                zone = zone
                            )
                        }
                    }
                    openSessions.clear()
                    continue
                }

                if (pkg !in trackedPackages) continue

                when (type) {
                    1 -> {
                        val existing = openSessions[pkg]
                        if (existing == null || (ts - existing) > MAX_STALE_SESSION_MS) {
                            openSessions[pkg] = ts
                        }
                    }
                    2, 23 -> {
                        val sessionStart = openSessions.remove(pkg)
                        if (sessionStart != null && ts > sessionStart &&
                            (ts - sessionStart) <= MAX_STALE_SESSION_MS
                        ) {
                            addSplitDuration(
                                targetMap = if (pkg == selfPackage) studyTotals else geminiTotals,
                                startMs = sessionStart,
                                endMs = ts,
                                zone = zone
                            )
                        }
                    }
                }
            }
        }

        // Close any still-active foreground sessions up to right now
        for ((activePkg, sessionStart) in openSessions) {
            val elapsed = nowMs - sessionStart
            val maxAllowed = if (activePkg == selfPackage) MAX_STALE_SESSION_MS else MAX_OPEN_EXTERNAL_MS
            if (elapsed in 1L..maxAllowed) {
                addSplitDuration(
                    targetMap = if (activePkg == selfPackage) studyTotals else geminiTotals,
                    startMs = sessionStart,
                    endMs = nowMs,
                    zone = zone
                )
            }
        }

        val combined = TreeMap<String, DailyStudyRecord>()
        val allEventDates = HashSet<String>().apply {
            addAll(studyTotals.keys)
            addAll(geminiTotals.keys)
        }
        for (dateKey in allEventDates) {
            val s = (studyTotals[dateKey] ?: 0L).coerceIn(0L, MAX_DAY_MS)
            val g = (geminiTotals[dateKey] ?: 0L).coerceIn(0L, MAX_DAY_MS)
            if (s > 0L || g > 0L) {
                combined[dateKey] = DailyStudyRecord(s, g)
            }
        }

        // Gentle backfill for older days (within last 14 days) if raw UsageEvents were pruned early
        val earliestEventDate = if (earliestEventMs < Long.MAX_VALUE) {
            Instant.ofEpochMilli(earliestEventMs).atZone(zone).toLocalDate()
        } else {
            today.plusDays(1)
        }

        try {
            val dailyBuckets = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                startMs,
                nowMs
            ).orEmpty()

            val fallbackStudy = mutableMapOf<String, Long>()
            val fallbackGemini = mutableMapOf<String, Long>()

            for (stat in dailyBuckets) {
                if (stat.packageName !in trackedPackages) continue
                if (stat.totalTimeInForeground <= 0L) continue
                val refTs = if (stat.lastTimeUsed > 0L) stat.lastTimeUsed else stat.firstTimeStamp
                val bucketDate = Instant.ofEpochMilli(refTs).atZone(zone).toLocalDate()
                if (!bucketDate.isBefore(earliestEventDate) || bucketDate.isBefore(startDate)) continue

                val key = bucketDate.format(DATE_FORMAT)
                if (stat.packageName == selfPackage) {
                    fallbackStudy[key] = (fallbackStudy[key] ?: 0L) + stat.totalTimeInForeground
                } else {
                    fallbackGemini[key] = (fallbackGemini[key] ?: 0L) + stat.totalTimeInForeground
                }
            }

            val fallbackDates = HashSet<String>().apply {
                addAll(fallbackStudy.keys)
                addAll(fallbackGemini.keys)
            }
            for (key in fallbackDates) {
                if (!combined.containsKey(key)) {
                    val s = (fallbackStudy[key] ?: 0L).coerceIn(0L, MAX_DAY_MS)
                    val g = (fallbackGemini[key] ?: 0L).coerceIn(0L, MAX_DAY_MS)
                    if (s > 0L || g > 0L) {
                        combined[key] = DailyStudyRecord(s, g)
                    }
                }
            }
        } catch (_: Throwable) {
        }

        return combined
    }

    private fun addSplitDuration(
        targetMap: MutableMap<String, Long>,
        startMs: Long,
        endMs: Long,
        zone: ZoneId
    ) {
        var cursor = startMs
        while (cursor < endMs) {
            val localDate = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
            val nextDayStart = localDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val chunkEnd = minOf(endMs, nextDayStart)
            val delta = chunkEnd - cursor
            if (delta > 0L) {
                val dateKey = localDate.format(DATE_FORMAT)
                targetMap[dateKey] = (targetMap[dateKey] ?: 0L) + delta
            }
            cursor = chunkEnd
        }
    }

    private fun isValidIsoDate(dateKey: String): Boolean {
        return try {
            LocalDate.parse(dateKey, DATE_FORMAT)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun formatDuration(ms: Long): String {
        val totalMinutes = ms / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0 -> String.format(Locale.US, "%dh %dm", hours, minutes)
            minutes > 0 -> String.format(Locale.US, "%dm", minutes)
            ms >= 1000L -> String.format(Locale.US, "%ds", ms / 1000L)
            else -> "0m"
        }
    }

    fun formatShortHours(ms: Long): String {
        val hours = ms / 3_600_000.0
        return when {
            ms <= 0L -> ""
            hours >= 10.0 -> String.format(Locale.US, "%.0fh", hours)
            hours >= 1.0 -> String.format(Locale.US, "%.1fh", hours)
            else -> String.format(Locale.US, "%dm", maxOf(1L, ms / 60_000L))
        }
    }
}
