package com.roottimer.app

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import java.io.File

object RootRunner {
    private const val MAX_LOGS = 4000
    private const val BIND_TIMEOUT_MS = 30_000L

    interface Listener {
        fun onRunStarted(trigger: RunTrigger, safeMode: Boolean)
        fun onLog(line: String)
        fun onRunFinished(result: RunResult)
        fun onServiceDisconnected()
    }

    data class Snapshot(
        val running: Boolean,
        val trigger: RunTrigger?,
        val safeMode: Boolean,
        val logs: List<String>,
    )

    data class RunResult(
        val id: Long,
        val trigger: RunTrigger,
        val safeMode: Boolean,
        val status: RunStatus,
        val exitCode: Int?,
        val ksuLoaded: Boolean,
        val logs: List<String>,
        val error: String?,
        val startedAt: Long,
        val finishedAt: Long,
        val rootedAt: Long? = null,
    )

    private class Session(
        val id: Long,
        val trigger: RunTrigger,
        val safeMode: Boolean,
        val startedAt: Long,
        val token: Long,
        val onLog: ((String) -> Unit)?,
        val onFinished: ((RunResult) -> Unit)?,
    ) {
        var launched = false
        var rootedAt: Long? = null
    }

    private class FinishedRun(
        val session: Session,
        val logs: List<String>,
        val listener: Listener?,
    )

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var appContext: Context? = null
    private var listener: Listener? = null
    private var service: IRootService? = null
    private var boundArgs: Shizuku.UserServiceArgs? = null
    private var boundConn: ServiceConnection? = null
    private var binding = false
    private var session: Session? = null
    private var generation = 0L
    private val logs = ArrayList<String>()
    private var bindTimeout: Runnable? = null
    private var initialized = false

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        onShizukuDead()
    }

    fun init(context: Context) {
        val app = context.applicationContext
        var first = false
        synchronized(lock) {
            if (appContext == null) appContext = app
            if (!initialized) {
                initialized = true
                first = true
            }
        }
        if (!first) return
        RunHistory.markStaleInterrupted(app)
        runCatching { Shizuku.addBinderDeadListener(binderDeadListener) }
    }

    fun attach(l: Listener): Snapshot = synchronized(lock) {
        listener = l
        Snapshot(
            running = session != null,
            trigger = session?.trigger,
            safeMode = session?.safeMode ?: false,
            logs = logs.toList(),
        )
    }

    fun detach(l: Listener) {
        val unbind: Boolean
        synchronized(lock) {
            if (listener === l) listener = null
            unbind = listener == null && session == null
        }
        if (unbind) unbindCurrent(true)
    }

    fun isRunning(): Boolean = synchronized(lock) { session != null }

    fun ensureBound(): Boolean {
        val ctx = synchronized(lock) { appContext } ?: return false
        synchronized(lock) {
            if (service != null || binding) return true
        }
        if (!Shizuku.pingBinder()) return false
        if (Shizuku.getVersion() >= 11 &&
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        val args = Shizuku.UserServiceArgs(
            ComponentName(ctx.packageName, RootService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("roottimer")
            .debuggable(false)
            .version(2)

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder?.pingBinder() != true) {
                    handleConnectionLost(this, "service binder died on connect")
                    return
                }
                val svc = IRootService.Stub.asInterface(binder)
                val active = synchronized(lock) {
                    if (boundConn !== this) return
                    service = svc
                    binding = false
                    cancelBindTimeoutLocked()
                    session
                }
                if (active != null) launch(active, svc)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                handleConnectionLost(this, "service disconnected")
            }

            override fun onBindingDied(name: ComponentName?) {
                handleConnectionLost(this, "service binding died")
            }

            override fun onNullBinding(name: ComponentName?) {
                handleConnectionLost(this, "service returned null binder")
            }
        }

        synchronized(lock) {
            if (service != null || binding) return true
            boundArgs = args
            boundConn = conn
            binding = true
        }

        val bound = runCatching { Shizuku.bindUserService(args, conn) }
            .onFailure {
                synchronized(lock) {
                    if (boundConn === conn) {
                        boundArgs = null
                        boundConn = null
                        binding = false
                    }
                }
            }
            .isSuccess
        return bound
    }

    fun startRun(
        trigger: RunTrigger,
        safeMode: Boolean,
        onLog: ((String) -> Unit)? = null,
        onFinished: ((RunResult) -> Unit)? = null,
    ): Boolean {
        val ctx = synchronized(lock) { appContext } ?: return false
        val startedAt = System.currentTimeMillis()
        val setup = synchronized(lock) {
            if (session != null) return false
            val token = ++generation
            val id = RunHistory.startRun(ctx, trigger, safeMode, startedAt)
            val created = Session(id, trigger, safeMode, startedAt, token, onLog, onFinished)
            session = created
            logs.clear()
            created to listener
        }
        val newSession = setup.first
        val currentListener = setup.second
        if (currentListener != null) {
            dispatch { currentListener.onRunStarted(trigger, safeMode) }
        }
        if (!Shizuku.pingBinder()) {
            finishSession(newSession.token, RunStatus.FAILED, -1, false, "Shizuku not connected")
            return true
        }
        launchOrBind(newSession.token)
        return true
    }

    fun cancelActive(reason: String): Boolean {
        val token = synchronized(lock) { session?.token } ?: return false
        finishSession(token, RunStatus.INTERRUPTED, null, false, reason)
        return true
    }

    fun queryRooted(): Boolean? {
        val fromProc = try {
            File("/proc/modules").useLines { lines ->
                lines.any { it.startsWith("kernelsu ") }
            }
        } catch (_: Exception) {
            null
        }
        if (fromProc != null) return fromProc
        val svc = synchronized(lock) { service }
        return if (svc != null) runCatching { svc.isRooted() }.getOrNull() else null
    }

    fun onShizukuDead() {
        val hadConnection = synchronized(lock) {
            val had = boundArgs != null || boundConn != null || service != null || binding
            boundArgs = null
            boundConn = null
            service = null
            binding = false
            cancelBindTimeoutLocked()
            had
        }
        val active = synchronized(lock) { session }
        if (active != null) {
            finishSession(active.token, RunStatus.INTERRUPTED, null, false, "Shizuku disconnected")
        } else if (hadConnection) {
            notifyServiceDisconnected()
        }
    }

    private fun launchOrBind(token: Long) {
        val existing = synchronized(lock) {
            val current = session
            if (current == null || current.token != token || current.launched) return
            val svc = service
            if (svc != null) {
                current.launched = true
                svc
            } else {
                null
            }
        }
        if (existing != null) {
            val current = synchronized(lock) { session }
            if (current != null && current.token == token) launch(current, existing)
            return
        }
        if (!ensureBound()) {
            finishSession(token, RunStatus.FAILED, -1, false, "Shizuku user service unavailable")
            return
        }
        val connected = synchronized(lock) {
            val current = session
            if (current == null || current.token != token || current.launched) return
            val svc = service
            if (svc != null) {
                current.launched = true
                svc
            } else {
                scheduleBindTimeoutLocked(token)
                null
            }
        }
        if (connected != null) {
            val current = synchronized(lock) { session }
            if (current != null && current.token == token) launch(current, connected)
        }
    }

    private fun scheduleBindTimeoutLocked(token: Long) {
        cancelBindTimeoutLocked()
        val timeout = Runnable {
            val expired = synchronized(lock) {
                val current = session
                if (current != null && current.token == token && !current.launched) {
                    cancelBindTimeoutLocked()
                    true
                } else {
                    false
                }
            }
            if (expired) {
                finishSession(token, RunStatus.FAILED, -1, false, "service bind timed out")
                unbindCurrent(true)
            }
        }
        bindTimeout = timeout
        main.postDelayed(timeout, BIND_TIMEOUT_MS)
    }

    private fun cancelBindTimeoutLocked() {
        bindTimeout?.let { main.removeCallbacks(it) }
        bindTimeout = null
    }

    private fun launch(s: Session, svc: IRootService) {
        val cb = object : IRootCallback.Stub() {
            override fun onLog(line: String) {
                appendLog(s.token, line)
            }

            override fun onComplete(exitCode: Int, ksuLoaded: Boolean) {
                completeFromService(s.token, exitCode, ksuLoaded)
            }
        }
        runCatching { svc.runExploit(cb) }
            .onFailure { e ->
                completeFromService(s.token, -1, false, "error: ${e.message}")
            }
    }

    private fun appendLog(token: Long, line: String) {
        val currentListener: Listener?
        val localLog: ((String) -> Unit)?
        var rooted: Pair<Long, Long>? = null
        val ctx: Context?
        synchronized(lock) {
            val current = session
            if (current == null || current.token != token) return
            if (logs.size < MAX_LOGS) logs.add(line)
            if (current.rootedAt == null && line.contains("KSU_LOADED")) {
                val now = System.currentTimeMillis()
                current.rootedAt = now
                rooted = current.id to now
            }
            currentListener = listener
            localLog = current.onLog
            ctx = appContext
        }
        rooted?.let { (id, at) -> ctx?.let { RunHistory.markRooted(it, id, at) } }
        if (currentListener != null) dispatch { currentListener.onLog(line) }
        if (localLog != null) dispatch { runCatching { localLog(line) } }
    }

    private fun completeFromService(
        token: Long,
        exitCode: Int,
        ksuLoaded: Boolean,
        error: String? = null,
    ) {
        val status = when {
            error != null -> RunStatus.FAILED
            ksuLoaded -> RunStatus.SUCCESS
            exitCode == 0 -> RunStatus.UNVERIFIED
            else -> RunStatus.FAILED
        }
        finishSession(token, status, exitCode, ksuLoaded, error)
    }

    private fun finishSession(
        token: Long,
        status: RunStatus,
        exitCode: Int?,
        ksuLoaded: Boolean,
        error: String?,
    ) {
        val ctx = synchronized(lock) { appContext } ?: return
        val finishedAt = System.currentTimeMillis()
        val finishedState = synchronized(lock) {
            val current = session
            if (current == null || current.token != token) return
            session = null
            cancelBindTimeoutLocked()
            if (error != null && logs.size < MAX_LOGS) logs.add(error)
            if (logs.size < MAX_LOGS) {
                logs.add("---- exit=${exitCode ?: "?"} ksuLoaded=$ksuLoaded ----")
            }
            FinishedRun(current, logs.toList(), listener)
        }
        val finished = finishedState.session
        val logCopy = finishedState.logs
        val currentListener = finishedState.listener
        val rootedAt = finished.rootedAt ?: if (ksuLoaded) finishedAt else null
        RunHistory.finishRun(
            context = ctx,
            id = finished.id,
            status = status,
            exitCode = exitCode,
            ksuLoaded = ksuLoaded,
            logs = logCopy,
            error = error,
            rootedAt = rootedAt,
            finishedAt = finishedAt,
        )
        val result = RunResult(
            id = finished.id,
            trigger = finished.trigger,
            safeMode = finished.safeMode,
            status = status,
            exitCode = exitCode,
            ksuLoaded = ksuLoaded,
            logs = logCopy,
            error = error,
            startedAt = finished.startedAt,
            finishedAt = finishedAt,
            rootedAt = rootedAt,
        )
        if (currentListener != null) dispatch { currentListener.onRunFinished(result) }
        finished.onFinished?.let { callback -> dispatch { runCatching { callback(result) } } }
        val unbind = synchronized(lock) { listener == null && session == null }
        if (unbind) unbindCurrent(true)
    }

    private fun handleConnectionLost(conn: ServiceConnection, reason: String) {
        synchronized(lock) {
            if (boundConn !== conn) return
            boundArgs = null
            boundConn = null
            service = null
            binding = false
            cancelBindTimeoutLocked()
        }
        val active = synchronized(lock) { session }
        if (active != null) {
            finishSession(active.token, RunStatus.INTERRUPTED, null, false, reason)
        } else {
            notifyServiceDisconnected()
        }
    }

    private fun notifyServiceDisconnected() {
        val currentListener = synchronized(lock) { listener }
        if (currentListener != null) dispatch { currentListener.onServiceDisconnected() }
    }

    private fun unbindCurrent(remove: Boolean) {
        val bindingState = synchronized(lock) {
            val currentArgs = boundArgs
            val currentConn = boundConn
            boundArgs = null
            boundConn = null
            service = null
            binding = false
            cancelBindTimeoutLocked()
            currentArgs to currentConn
        }
        val args = bindingState.first
        val conn = bindingState.second
        if (args != null && conn != null) {
            runCatching { Shizuku.unbindUserService(args, conn, remove) }
        }
    }

    private fun dispatch(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            main.post(block)
        }
    }
}
