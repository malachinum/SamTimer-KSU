package com.roottimer.app

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.roottimer.app.ui.Accent
import com.roottimer.app.ui.Danger
import com.roottimer.app.ui.RootScreen
import com.roottimer.app.ui.RootTimerColors
import com.roottimer.app.ui.TextSecondary
import com.roottimer.app.ui.Warn
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MainActivity : ComponentActivity() {

    private val main = Handler(Looper.getMainLooper())
    private val destroyed = AtomicBoolean(false)
    private val settleToken = AtomicLong(0)

    private var rootLabel by mutableStateOf("")
    private var rootDetail by mutableStateOf(" ")
    private var rootDot by mutableStateOf(Color(0xFF8B98A5))
    private var shizukuLabel by mutableStateOf("")
    private var shizukuDot by mutableStateOf(Color(0xFF8B98A5))
    private var runLabel by mutableStateOf("")
    private var runEnabled by mutableStateOf(false)
    private var isRunning by mutableStateOf(false)
    private var statusText by mutableStateOf("")
    private var statusColor by mutableStateOf(Color(0xFF8B98A5))
    private var autoRoot by mutableStateOf(false)
    private var safeMode by mutableStateOf(false)
    private var showRunConfirm by mutableStateOf(false)
    private var showAutoConfirm by mutableStateOf(false)
    private var showHistory by mutableStateOf(false)
    private var history by mutableStateOf<List<RunRecord>>(emptyList())
    private val logs = mutableStateListOf<String>()

    private var pendingRunAfterPermission = false
    private var keepScreenOn = false

    private val runnerListener = object : RootRunner.Listener {
        override fun onRunStarted(trigger: RunTrigger, safeMode: Boolean) {
            if (destroyed.get()) return
            logs.clear()
            appendLog(getString(R.string.log_run_started))
            updateRunningUi(true)
            setStatus(getString(R.string.status_running), Warn)
        }

        override fun onLog(line: String) {
            if (destroyed.get()) return
            appendLog(line)
        }

        override fun onRunFinished(result: RootRunner.RunResult) {
            if (destroyed.get()) return
            handleRunFinished(result)
        }

        override fun onServiceDisconnected() {
            if (destroyed.get()) return
            if (!isRunning) {
                setStatus(getString(R.string.status_service_disconnected), Danger)
            }
        }
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQ_PERM &&
                grantResult == PackageManager.PERMISSION_GRANTED
            ) {
                main.post {
                    if (destroyed.get()) return@post
                    appendLog(getString(R.string.log_granted))
                    RootRunner.ensureBound()
                    if (pendingRunAfterPermission) beginRun()
                }
            } else if (requestCode == REQ_PERM) {
                main.post {
                    if (destroyed.get()) return@post
                    pendingRunAfterPermission = false
                    appendLog(getString(R.string.log_permission_denied))
                    setStatus(getString(R.string.status_permission_denied), Danger)
                    if (isRunning) updateRunningUi(false)
                    rootLabel = getString(R.string.root_unknown)
                    rootDetail = getString(R.string.root_unknown_detail)
                    rootDot = Warn
                }
            }
        }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        main.post {
            if (destroyed.get()) return@post
            shizukuLabel = getString(R.string.shizuku_connected)
            shizukuDot = Accent
            runEnabled = !isRunning
            if (checkPermission()) {
                RootRunner.ensureBound()
            } else if (!pendingRunAfterPermission) {
                runCatching { Shizuku.requestPermission(REQ_PERM) }
            }
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        main.post {
            if (destroyed.get()) return@post
            shizukuLabel = getString(R.string.shizuku_dead)
            shizukuDot = Danger
            if (!isRunning) {
                runEnabled = false
                setStatus(getString(R.string.status_shizuku_dead), Danger)
            }
            RootRunner.onShizukuDead()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        autoRoot = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
            .getBoolean(Prefs.AUTO_ROOT, false)
        safeMode = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
            .getBoolean(Prefs.SAFE_MODE, false)
        rootLabel = getString(R.string.root_checking)
        shizukuLabel = getString(R.string.shizuku_checking)
        runLabel = getString(R.string.run_root)

        RootRunner.init(applicationContext)
        history = RunHistory.load(this)

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        if (Shizuku.pingBinder()) {
            shizukuLabel = getString(R.string.shizuku_connected)
            shizukuDot = Accent
            runEnabled = true
            if (checkPermission()) RootRunner.ensureBound()
        } else {
            shizukuLabel = getString(R.string.shizuku_waiting)
            shizukuDot = Warn
            setStatus(getString(R.string.status_shizuku_start), Warn)
        }

        val snapshot = RootRunner.attach(runnerListener)
        if (snapshot.running) {
            logs.clear()
            logs.addAll(snapshot.logs)
            updateRunningUi(true)
            setStatus(getString(R.string.status_running), Warn)
        } else {
            updateRootBadge()
        }

        setContent {
            MaterialTheme(colorScheme = RootTimerColors) {
                RootScreen(
                    rootLabel = rootLabel,
                    rootDetail = rootDetail,
                    rootDot = rootDot,
                    shizukuLabel = shizukuLabel,
                    shizukuDot = shizukuDot,
                    statusText = statusText,
                    statusColor = statusColor,
                    runLabel = runLabel,
                    runEnabled = runEnabled,
                    isRunning = isRunning,
                    autoRoot = autoRoot,
                    logs = logs,
                    onRun = { showRunConfirm = true },
                    onAutoToggle = { checked ->
                        if (checked) showAutoConfirm = true
                        else {
                            autoRoot = false
                            getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
                                .edit().putBoolean(Prefs.AUTO_ROOT, false).apply()
                            appendLog(getString(R.string.log_auto_off))
                        }
                    },
                    safeMode = safeMode,
                    onSafeToggle = { checked ->
                        safeMode = checked
                        getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
                            .edit().putBoolean(Prefs.SAFE_MODE, checked).apply()
                        if (checked) appendLog("safe mode: next run blocks modules + script dirs")
                        else appendLog("safe mode off: next run restores modules + script dirs")
                    },
                    history = history,
                    showHistory = showHistory,
                    onOpenHistory = {
                        refreshHistory()
                        showHistory = true
                    },
                    onCloseHistory = { showHistory = false },
                    onClearHistory = {
                        RunHistory.clear(this)
                        refreshHistory()
                    },
                )

                if (showRunConfirm) {
                    val alreadyRooted = rootDot == Accent
                    AlertDialog(
                        onDismissRequest = { showRunConfirm = false },
                        title = {
                            Text(
                                stringResource(
                                    if (alreadyRooted) R.string.dialog_rerun_title
                                    else R.string.dialog_run_title
                                ),
                                fontWeight = FontWeight.Bold
                            )
                        },
                        text = {
                            Text(
                                stringResource(
                                    if (alreadyRooted) R.string.dialog_rerun_msg
                                    else R.string.dialog_run_msg
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showRunConfirm = false
                                startRun()
                            }) { Text(stringResource(R.string.dialog_confirm_run), fontWeight = FontWeight.Bold) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showRunConfirm = false }) { Text(stringResource(R.string.dialog_cancel)) }
                        },
                    )
                }

                if (showAutoConfirm) {
                    AlertDialog(
                        onDismissRequest = {
                            showAutoConfirm = false
                            autoRoot = false
                        },
                        title = { Text(stringResource(R.string.dialog_auto_title), fontWeight = FontWeight.Bold) },
                        text = {
                            Text(stringResource(R.string.dialog_auto_msg))
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showAutoConfirm = false
                                autoRoot = true
                                getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
                                    .edit().putBoolean(Prefs.AUTO_ROOT, true).apply()
                                appendLog(getString(R.string.log_auto_on))
                                requestNotifPermissionIfNeeded()
                            }) { Text(stringResource(R.string.dialog_auto_confirm), fontWeight = FontWeight.Bold) }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                showAutoConfirm = false
                                autoRoot = false
                            }) { Text(stringResource(R.string.dialog_cancel)) }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (destroyed.get()) return
        refreshHistory()
        main.post(badgePoller)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(badgePoller)
    }

    override fun onDestroy() {
        destroyed.set(true)
        settleToken.incrementAndGet()
        main.removeCallbacksAndMessages(null)
        updateKeepScreenOn(false)
        runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
        runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionResultListener) }
        RootRunner.detach(runnerListener)
        super.onDestroy()
    }

    private val badgePoller = object : Runnable {
        override fun run() {
            if (destroyed.get()) return
            updateRootBadge()
            main.postDelayed(this, 3000)
        }
    }

    private fun updateRootBadge() {
        if (destroyed.get() || RootRunner.isRunning() || isRunning) return
        val rooted = RootRunner.queryRooted() ?: run {
            rootLabel = getString(R.string.root_unknown)
            rootDetail = getString(R.string.root_unknown_detail)
            rootDot = Warn
            return
        }
        if (rooted) {
            rootLabel = getString(R.string.root_rooted)
            rootDetail = getString(R.string.root_rooted_detail)
            rootDot = Accent
            runLabel = getString(R.string.run_reroot)
        } else {
            rootLabel = getString(R.string.root_not_rooted)
            rootDetail = getString(R.string.root_not_detail)
            rootDot = TextSecondary
            runLabel = getString(R.string.run_root)
        }
    }

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF
            )
        }
    }

    private fun startRun() {
        if (destroyed.get() || RootRunner.isRunning() || isRunning) return
        val remain = bootSettleRemainingMs()
        if (remain > 0) {
            waitBootSettle(remain)
            return
        }
        pendingRunAfterPermission = false
        if (Shizuku.getVersion() >= 11 && !checkPermission()) {
            pendingRunAfterPermission = true
            updateRunningUi(true)
            setStatus(getString(R.string.status_requesting), Warn)
            runCatching { Shizuku.requestPermission(REQ_PERM) }
                .onFailure {
                    pendingRunAfterPermission = false
                    updateRunningUi(false)
                    appendLog("error: ${it.message}")
                    setStatus(getString(R.string.status_request_failed), Danger)
                }
            return
        }
        beginRun()
    }

    private fun beginRun() {
        pendingRunAfterPermission = false
        if (destroyed.get()) return
        if (!RootRunner.startRun(RunTrigger.MANUAL, safeMode)) {
            updateRunningUi(false)
            appendLog("error: run could not start (Shizuku unavailable or busy)")
            setStatus(getString(R.string.status_error), Danger)
            return
        }
        updateRunningUi(true)
        setStatus(getString(R.string.status_running), Warn)
    }

    private fun bootSettleRemainingMs(): Long {
        val at = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
            .getLong(Prefs.BOOT_AT_ELAPSED, -1L)
        if (at < 0) return 0L
        val delta = android.os.SystemClock.elapsedRealtime() - at
        return if (delta in 0 until BOOT_SETTLE_MS) BOOT_SETTLE_MS - delta else 0L
    }

    private fun waitBootSettle(remainMs: Long) {
        updateRunningUi(true)
        appendLog(getString(R.string.log_settle_wait, (remainMs + 999) / 1000))
        val token = settleToken.incrementAndGet()
        Thread {
            var left = remainMs
            while (left > 0) {
                if (destroyed.get() || settleToken.get() != token) return@Thread
                val remaining = left
                main.post {
                    if (!destroyed.get() && settleToken.get() == token) {
                        setStatus(getString(R.string.status_settle_fmt, (remaining + 999) / 1000), Warn)
                    }
                }
                val step = minOf(1_000L, left)
                try {
                    Thread.sleep(step)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                left -= step
            }
            main.post {
                if (destroyed.get() || settleToken.get() != token) return@post
                appendLog(getString(R.string.log_settle_done))
                updateRunningUi(false)
                updateRootBadge()
                startRun()
            }
        }.start()
    }

    private fun handleRunFinished(result: RootRunner.RunResult) {
        appendLog(getString(R.string.log_exit_fmt, result.exitCode ?: -1, result.ksuLoaded))
        when (result.status) {
            RunStatus.SUCCESS -> {
                appendLog(getString(R.string.log_root_ok))
                setStatus(getString(R.string.status_root_ok), Accent)
            }
            RunStatus.UNVERIFIED -> {
                appendLog(getString(R.string.log_unverified))
                setStatus(getString(R.string.status_done_unverified), Warn)
            }
            RunStatus.INTERRUPTED -> {
                result.error?.let { appendLog("error: $it") }
                appendLog(getString(R.string.log_run_interrupted))
                setStatus(getString(R.string.status_run_interrupted), Danger)
            }
            RunStatus.FAILED -> {
                result.error?.let { appendLog("error: $it") }
                appendLog(getString(R.string.log_failed))
                setStatus(getString(R.string.status_failed_fmt, result.exitCode ?: -1), Danger)
            }
            RunStatus.RUNNING -> Unit
        }
        updateRunningUi(false)
        refreshHistory()
        updateRootBadge()
    }

    private fun updateRunningUi(active: Boolean) {
        isRunning = active
        runEnabled = !active && runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        runLabel = when {
            active -> getString(R.string.run_running)
            rootDot == Accent -> getString(R.string.run_reroot)
            else -> getString(R.string.run_root)
        }
        updateKeepScreenOn(active)
    }

    private fun updateKeepScreenOn(active: Boolean) {
        if (active == keepScreenOn) return
        keepScreenOn = active
        if (active) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun refreshHistory() {
        history = RunHistory.load(this)
    }

    private fun checkPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    private fun appendLog(line: String) {
        if (logs.size >= 4000) return
        logs.add(line)
    }

    private fun setStatus(text: String, color: Color) {
        statusText = text
        statusColor = color
    }

    companion object {
        private const val REQ_PERM = 101
        private const val REQ_NOTIF = 102
        private const val BOOT_SETTLE_MS = 180_000L
    }
}
