package com.roottimer.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class RunTrigger(val key: String) {
    MANUAL("manual"),
    AUTO("auto");

    companion object {
        fun fromKey(key: String?): RunTrigger =
            entries.firstOrNull { it.key == key } ?: MANUAL
    }
}

enum class RunStatus(val key: String) {
    RUNNING("running"),
    SUCCESS("success"),
    UNVERIFIED("unverified"),
    FAILED("failed"),
    INTERRUPTED("interrupted");

    companion object {
        fun fromKey(key: String?): RunStatus =
            entries.firstOrNull { it.key == key } ?: FAILED
    }
}

data class RunRecord(
    val id: Long,
    val trigger: RunTrigger,
    val status: RunStatus,
    val exitCode: Int?,
    val ksuLoaded: Boolean,
    val safeMode: Boolean,
    val startedAt: Long,
    val finishedAt: Long?,
    val rootedAt: Long? = null,
    val logs: List<String>,
    val error: String? = null,
)

object RunHistory {
    private const val PREFS = "roottimer_run_history"
    private const val KEY = "runs"
    private const val MAX_RUNS = 25
    private const val MAX_LOGS = 1500

    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<RunRecord> = synchronized(lock) {
        loadLocked(context)
    }

    fun startRun(
        context: Context,
        trigger: RunTrigger,
        safeMode: Boolean,
        startedAt: Long,
        initialLogs: List<String> = emptyList(),
    ): Long = synchronized(lock) {
        val records = loadLocked(context)
        val id = maxOf(
            System.currentTimeMillis(),
            (records.maxOfOrNull { it.id } ?: 0L) + 1,
        )
        val record = RunRecord(
            id = id,
            trigger = trigger,
            status = RunStatus.RUNNING,
            exitCode = null,
            ksuLoaded = false,
            safeMode = safeMode,
            startedAt = startedAt,
            finishedAt = null,
            logs = initialLogs.takeLast(MAX_LOGS),
        )
        saveLocked(context, records + record)
        id
    }

    fun finishRun(
        context: Context,
        id: Long,
        status: RunStatus,
        exitCode: Int?,
        ksuLoaded: Boolean,
        logs: List<String>,
        error: String?,
        rootedAt: Long?,
        finishedAt: Long,
    ): RunRecord? = synchronized(lock) {
        val records = loadLocked(context)
        val index = records.indexOfFirst { it.id == id }
        if (index < 0) return null
        val updated = records[index].copy(
            status = status,
            exitCode = exitCode,
            ksuLoaded = ksuLoaded,
            finishedAt = finishedAt,
            rootedAt = rootedAt,
            logs = logs.takeLast(MAX_LOGS),
            error = error,
        )
        val next = records.toMutableList().also { it[index] = updated }
        saveLocked(context, next)
        updated
    }

    fun markRooted(context: Context, id: Long, rootedAt: Long) = synchronized(lock) {
        val records = loadLocked(context)
        val index = records.indexOfFirst { it.id == id }
        if (index < 0 || records[index].rootedAt != null) return
        val next = records.toMutableList().also {
            it[index] = it[index].copy(rootedAt = rootedAt)
        }
        saveLocked(context, next)
    }

    fun markStaleInterrupted(context: Context) = synchronized(lock) {
        val records = loadLocked(context)
        val now = System.currentTimeMillis()
        var changed = false
        val next = records.map { record ->
            if (record.status != RunStatus.RUNNING) {
                record
            } else {
                changed = true
                record.copy(
                    status = RunStatus.INTERRUPTED,
                    finishedAt = now,
                    error = record.error ?: "app process ended before the run finished",
                )
            }
        }
        if (changed) saveLocked(context, next)
    }

    fun clear(context: Context) = synchronized(lock) {
        prefs(context).edit().remove(KEY).apply()
    }

    private fun loadLocked(context: Context): List<RunRecord> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val records = ArrayList<RunRecord>(array.length())
            for (i in 0 until array.length()) {
                records.add(parse(array.getJSONObject(i)))
            }
            records.sortedByDescending { it.startedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveLocked(context: Context, records: List<RunRecord>) {
        val array = JSONArray()
        records.sortedByDescending { it.startedAt }
            .take(MAX_RUNS)
            .forEach { array.put(toJson(it)) }
        prefs(context).edit().putString(KEY, array.toString()).apply()
    }

    private fun toJson(record: RunRecord): JSONObject = JSONObject().apply {
        put("id", record.id)
        put("trigger", record.trigger.key)
        put("status", record.status.key)
        put("exitCode", record.exitCode ?: JSONObject.NULL)
        put("ksuLoaded", record.ksuLoaded)
        put("safeMode", record.safeMode)
        put("startedAt", record.startedAt)
        put("finishedAt", record.finishedAt ?: JSONObject.NULL)
        put("rootedAt", record.rootedAt ?: JSONObject.NULL)
        put("logs", JSONArray().apply {
            record.logs.takeLast(MAX_LOGS).forEach { put(it) }
        })
        put("error", record.error ?: JSONObject.NULL)
    }

    private fun parse(json: JSONObject): RunRecord {
        val logs = ArrayList<String>()
        json.optJSONArray("logs")?.let { array ->
            for (i in 0 until array.length()) logs.add(array.optString(i))
        }
        return RunRecord(
            id = json.optLong("id"),
            trigger = RunTrigger.fromKey(json.optString("trigger")),
            status = RunStatus.fromKey(json.optString("status")),
            exitCode = if (json.has("exitCode") && !json.isNull("exitCode"))
                json.optInt("exitCode") else null,
            ksuLoaded = json.optBoolean("ksuLoaded"),
            safeMode = json.optBoolean("safeMode"),
            startedAt = json.optLong("startedAt"),
            finishedAt = if (json.has("finishedAt") && !json.isNull("finishedAt"))
                json.optLong("finishedAt") else null,
            rootedAt = if (json.has("rootedAt") && !json.isNull("rootedAt"))
                json.optLong("rootedAt") else null,
            logs = logs,
            error = if (json.has("error") && !json.isNull("error"))
                json.optString("error") else null,
        )
    }
}
