package dev.phoneagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Shortcut(val name: String, val task: String)

/** days: bitmask, Mon = 1 ... Sun = 64. 0 means "once". */
data class Schedule(val id: Int, val task: String, val hour: Int, val minute: Int, val days: Int, val enabled: Boolean)

data class Run(val ts: Long, val task: String, val ok: Boolean, val summary: String, val log: List<String>)

/** Small JSON-in-SharedPreferences store for shortcuts, schedules and run history. */
object Store {
    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("nexie_data", Context.MODE_PRIVATE)

    // ── shortcuts ──
    fun shortcuts(c: Context): List<Shortcut> = readArray(c, "shortcuts").map {
        Shortcut(it.optString("name"), it.optString("task"))
    }

    fun saveShortcuts(c: Context, list: List<Shortcut>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("name", it.name).put("task", it.task)) }
        sp(c).edit().putString("shortcuts", a.toString()).apply()
    }

    // ── schedules ──
    fun schedules(c: Context): List<Schedule> = readArray(c, "schedules").map {
        Schedule(it.optInt("id"), it.optString("task"), it.optInt("h"), it.optInt("m"), it.optInt("days"), it.optBoolean("on", true))
    }

    fun saveSchedules(c: Context, list: List<Schedule>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("task", it.task).put("h", it.hour).put("m", it.minute)
                .put("days", it.days).put("on", it.enabled))
        }
        sp(c).edit().putString("schedules", a.toString()).apply()
    }

    fun addSchedule(c: Context, task: String, hour: Int, minute: Int, days: Int): Schedule {
        val list = schedules(c)
        val s = Schedule((list.maxOfOrNull { it.id } ?: 0) + 1, task, hour, minute, days, true)
        saveSchedules(c, list + s)
        Scheduler.schedule(c, s)
        return s
    }

    // ── run history (newest first, capped) ──
    fun runs(c: Context): List<Run> = readArray(c, "runs").map { o ->
        val l = o.optJSONArray("log") ?: JSONArray()
        Run(o.optLong("ts"), o.optString("task"), o.optBoolean("ok"), o.optString("summary"),
            (0 until l.length()).map { l.optString(it) })
    }

    fun addRun(c: Context, r: Run) {
        val all = (listOf(r) + runs(c)).take(40)
        saveRuns(c, all)
    }

    fun saveRuns(c: Context, all: List<Run>) {
        val a = JSONArray()
        all.forEach {
            a.put(JSONObject().put("ts", it.ts).put("task", it.task).put("ok", it.ok).put("summary", it.summary)
                .put("log", JSONArray(it.log.take(120))))
        }
        sp(c).edit().putString("runs", a.toString()).apply()
    }

    private fun readArray(c: Context, key: String): List<JSONObject> {
        val a = runCatching { JSONArray(sp(c).getString(key, "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
}
