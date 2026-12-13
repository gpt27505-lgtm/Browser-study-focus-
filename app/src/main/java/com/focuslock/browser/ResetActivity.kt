package com.focuslock.browser

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.nio.file.Files

/**
 * Isolated wiper activity running in android:process=":wiper" (never initializes WebView).
 * Kills the main Chromium/WebView process, deletes all app storage directories on disk
 * (matching Android Settings -> Clear App Data), and relaunches MainActivity fresh.
 */
class ResetActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MAIN_PID = "extra_main_pid"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(buildWipingScreen())
        hideSystemBars()

        val mainPid = intent.getIntExtra(EXTRA_MAIN_PID, -1)

        // Small delay ensures ResetActivity is solidly in the foreground before killing main process
        Handler(Looper.getMainLooper()).postDelayed({
            Thread {
                killMainProcessAndWait(mainPid)
                wipeAllAppDataDirectories()

                runOnUiThread {
                    val relaunchIntent = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        putExtra(MainActivity.EXTRA_JUST_RESET, true)
                    }
                    startActivity(relaunchIntent)
                    finish()

                    // Exit the temporary :wiper process cleanly so it uses zero RAM
                    Handler(Looper.getMainLooper()).postDelayed({
                        Process.killProcess(Process.myPid())
                    }, 250L)
                }
            }.start()
        }, 120L)
    }

    private fun buildWipingScreen(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            addView(ProgressBar(this@ResetActivity))

            addView(TextView(this@ResetActivity).apply {
                text = "Wiping all app data..."
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setPadding(0, dp(16), 0, 0)
            })
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun killMainProcessAndWait(mainPid: Int) {
        if (mainPid > 0 && mainPid != Process.myPid()) {
            try {
                Process.killProcess(mainPid)
            } catch (_: Throwable) {
            }

            val deadline = System.currentTimeMillis() + 1000L
            while (File("/proc/$mainPid").exists() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(40L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        // Extra settle window so all Chromium SQLite/LevelDB handles are fully released
        try {
            Thread.sleep(200L)
        } catch (_: InterruptedException) {
        }
    }

    private fun wipeAllAppDataDirectories() {
        val rootDataDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            applicationContext.dataDir
        } else {
            File(applicationInfo.dataDir)
        }

        // Preserve Android system-managed library/runtime folders
        val preservedDirs = setOf("lib", "oat", "code_cache")

        // Deletes app_webview, app_textures, databases, files, shared_prefs, cache, no_backup, etc.
        rootDataDir.listFiles()?.forEach { entry ->
            if (entry.name !in preservedDirs) {
                deleteSafely(entry)
            }
        }

        // Clear contents inside cache directories without breaking system folder permissions
        codeCacheDir?.listFiles()?.forEach { deleteSafely(it) }
        cacheDir?.listFiles()?.forEach { deleteSafely(it) }
        externalCacheDir?.listFiles()?.forEach { deleteSafely(it) }
    }

    private fun deleteSafely(target: File) {
        try {
            val isSymlink = Files.isSymbolicLink(target.toPath())
            if (!isSymlink && target.isDirectory) {
                target.listFiles()?.forEach { child ->
                    deleteSafely(child)
                }
            }
            target.delete()
        } catch (_: Throwable) {
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
