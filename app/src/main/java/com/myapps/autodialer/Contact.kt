package com.myapps.autodialer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Result / state of each number in the list. */
enum class CallStatus(val label: String, val color: Long) {
    PENDING("Pending", 0xFF9E9E9E),
    CALLING("Calling…", 0xFF1E88E5),
    ANSWERED("Answered", 0xFF43A047),
    NO_ANSWER("No answer", 0xFFFB8C00),
    BUSY("Busy", 0xFFE53935),
    CALLED("Called", 0xFF5E35B1),
    CALL_BACK("Call back", 0xFF00897B),
    WRONG_NUMBER("Wrong number", 0xFF6D4C41),
    SKIPPED("Skipped", 0xFF757575),
    FAILED("Failed", 0xFFB71C1C),
    LIKELY_BLOCKED("Likely blocked", 0xFFAD1457)
}

data class Contact(
    val id: Long,
    val name: String,
    val number: String,
    val status: CallStatus = CallStatus.PENDING,
    val notes: String = "",
    val attempts: Int = 0,
    val durationSec: Long = 0,
    val lastCalled: Long = 0,
    val quickDrops: Int = 0 // quick disconnects in a row
) {
    fun displayName(): String = name.ifBlank { number }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("number", number)
        put("status", status.name)
        put("notes", notes)
        put("attempts", attempts)
        put("durationSec", durationSec)
        put("lastCalled", lastCalled)
        put("quickDrops", quickDrops)
    }

    companion object {
        fun fromJson(o: JSONObject) = Contact(
            id = o.getLong("id"),
            name = o.optString("name"),
            number = o.optString("number"),
            status = runCatching { CallStatus.valueOf(o.optString("status")) }
                .getOrDefault(CallStatus.PENDING),
            notes = o.optString("notes"),
            attempts = o.optInt("attempts"),
            durationSec = o.optLong("durationSec"),
            lastCalled = o.optLong("lastCalled"),
            quickDrops = o.optInt("quickDrops")
        )
    }
}

/** Saves the list on the phone so it survives closing the app. */
class ContactStore(context: Context) {
    private val prefs = context.getSharedPreferences("autodialer", Context.MODE_PRIVATE)

    fun load(): List<Contact> {
        val json = prefs.getString("contacts", null) ?: return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { Contact.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(list: List<Contact>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("contacts", arr.toString()).apply()
    }

    fun loadDelay(): Int = prefs.getInt("delay", 5)
    fun saveDelay(seconds: Int) = prefs.edit().putInt("delay", seconds).apply()

    fun loadRingTimeout(): Int = prefs.getInt("ringTimeout", 30)
    fun saveRingTimeout(seconds: Int) = prefs.edit().putInt("ringTimeout", seconds).apply()

    fun loadRounds(): Int = prefs.getInt("rounds", 1)
    fun saveRounds(rounds: Int) = prefs.edit().putInt("rounds", rounds).apply()
}
