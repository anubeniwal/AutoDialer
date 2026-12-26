package com.myapps.autodialer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The "brain" of the app: keeps the list, places calls one by one,
 * notices when each call ends, waits the delay, then dials the next.
 */
object DialerController {
    private const val CALL_START_TIMEOUT_MS = 25_000L
    private const val CALL_LOG_DELAY_MS = 2_000L

    private lateinit var appContext: Context
    private lateinit var store: ContactStore
    private val handler = Handler(Looper.getMainLooper())
    private var initialized = false
    private var listenerRegistered = false
    private var phoneListenerRef: Any? = null // strong reference so it isn't garbage-collected

    // ---- State the screen shows ----
    val contacts = mutableStateListOf<Contact>()
    var isRunning by mutableStateOf(false)
        private set
    var isPaused by mutableStateOf(false)
        private set
    var delaySeconds by mutableIntStateOf(5)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    var currentCallId by mutableStateOf<Long?>(null)
        private set
    var nextUpId by mutableStateOf<Long?>(null)
        private set
    var permissionsOk by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    private var callStartTime = 0L
    private var sawOffhook = false
    private var phoneState = TelephonyManager.CALL_STATE_IDLE

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        store = ContactStore(appContext)
        val saved = store.load().map {
            if (it.status == CallStatus.CALLING) it.copy(status = CallStatus.PENDING) else it
        }
        contacts.addAll(saved)
        delaySeconds = store.loadDelay()
        initialized = true
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    fun refreshPermissions() {
        permissionsOk = has(Manifest.permission.CALL_PHONE) && has(Manifest.permission.READ_PHONE_STATE)
        if (permissionsOk) registerCallListener()
    }

    // ---- Detecting call start / end ----
    private fun registerCallListener() {
        if (listenerRegistered) return
        val tm = appContext.getSystemService(TelephonyManager::class.java) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) = onPhoneState(state)
                }
                tm.registerTelephonyCallback(appContext.mainExecutor, cb)
                phoneListenerRef = cb
            } else {
                @Suppress("DEPRECATION")
                val l = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = onPhoneState(state)
                }
                @Suppress("DEPRECATION")
                tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
                phoneListenerRef = l
            }
            listenerRegistered = true
        } catch (e: SecurityException) {
            message = "Phone state permission missing"
        }
    }

    private fun onPhoneState(state: Int) {
        phoneState = state
        val id = currentCallId ?: return
        when (state) {
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                sawOffhook = true
                handler.removeCallbacks(watchdog)
            }
            TelephonyManager.CALL_STATE_IDLE -> if (sawOffhook) {
                sawOffhook = false
                // Give the phone a moment to write the call log entry
                handler.postDelayed({ finishCall(id) }, CALL_LOG_DELAY_MS)
            }
        }
    }

    // ---- Controls ----
    fun start() {
        if (!permissionsOk) { message = "Please allow the Phone permissions first"; return }
        val next = findNextPending()
        if (next == null) {
            message = "No pending numbers. Add numbers or use \"Redial unanswered\"."
            return
        }
        isRunning = true
        isPaused = false
        if (currentCallId == null) placeCall(next)
    }

    fun pause() {
        if (!isRunning) return
        isPaused = true
        cancelCountdown()
    }

    fun resume() {
        if (!isRunning) return
        isPaused = false
        if (currentCallId == null) scheduleNext()
    }

    fun stop() {
        isRunning = false
        isPaused = false
        cancelCountdown()
    }

    fun skipNext() {
        val id = nextUpId ?: return
        update(id) { it.copy(status = CallStatus.SKIPPED) }
        scheduleNext()
    }

    fun callNow(id: Long) {
        if (!permissionsOk) { message = "Please allow the Phone permissions first"; return }
        if (currentCallId != null) { message = "Wait for the current call to finish"; return }
        val c = contacts.firstOrNull { it.id == id } ?: return
        cancelCountdown()
        placeCall(c)
    }

    fun setDelay(seconds: Int) {
        delaySeconds = seconds.coerceIn(0, 120)
        store.saveDelay(delaySeconds)
    }

    // ---- The calling loop ----
    private fun findNextPending(): Contact? =
        contacts.firstOrNull { it.status == CallStatus.PENDING && it.id != currentCallId }

    private fun cancelCountdown() {
        handler.removeCallbacks(tick)
        nextUpId = null
        countdown = 0
    }

    private fun continueIfActive() {
        if (isRunning && !isPaused) scheduleNext()
    }

    private fun scheduleNext() {
        handler.removeCallbacks(tick)
        val next = findNextPending()
        if (next == null) {
            isRunning = false
            isPaused = false
            nextUpId = null
            countdown = 0
            message = "All numbers done ✅"
            return
        }
        nextUpId = next.id
        countdown = delaySeconds
        if (delaySeconds <= 0) handler.post(tick) else handler.postDelayed(tick, 1000)
    }

    private val tick = object : Runnable {
        override fun run() {
            countdown -= 1
            if (countdown > 0) { handler.postDelayed(this, 1000); return }
            countdown = 0
            // If the phone is busy (e.g. an incoming call), wait.
            if (phoneState != TelephonyManager.CALL_STATE_IDLE) { handler.postDelayed(this, 1000); return }
            val next = contacts.firstOrNull { it.id == nextUpId }
            nextUpId = null
            if (next != null && next.status == CallStatus.PENDING) placeCall(next) else scheduleNext()
        }
    }

    private val watchdog = Runnable {
        val id = currentCallId ?: return@Runnable
        update(id) { if (it.status == CallStatus.CALLING) it.copy(status = CallStatus.FAILED) else it }
        currentCallId = null
        message = "Call didn't start. Check your SIM / default calling account."
        continueIfActive()
    }

    @SuppressLint("MissingPermission")
    private fun placeCall(c: Contact) {
        if (!permissionsOk) { message = "Please allow the Phone permissions first"; stop(); return }
        currentCallId = c.id
        sawOffhook = false
        callStartTime = System.currentTimeMillis()
        update(c.id) { it.copy(status = CallStatus.CALLING, attempts = it.attempts + 1, lastCalled = callStartTime) }

        val uri = Uri.fromParts("tel", c.number, null)
        try {
            val telecom = appContext.getSystemService(TelecomManager::class.java)
            telecom.placeCall(uri, Bundle())
        } catch (e: Exception) {
            try {
                appContext.startActivity(
                    Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e2: Exception) {
                update(c.id) { it.copy(status = CallStatus.FAILED) }
                currentCallId = null
                message = "Could not call ${c.number}"
                continueIfActive()
                return
            }
        }
        handler.postDelayed(watchdog, CALL_START_TIMEOUT_MS)
    }

    private fun finishCall(id: Long) {
        if (currentCallId != id) return
        val duration = readLastCallDuration()
        update(id) { c ->
            val auto = when {
                duration == null -> CallStatus.CALLED // no call-log permission
                duration > 0 -> CallStatus.ANSWERED
                else -> CallStatus.NO_ANSWER
            }
            // If you already marked a result during the call, keep yours.
            c.copy(
                status = if (c.status == CallStatus.CALLING) auto else c.status,
                durationSec = duration ?: c.durationSec
            )
        }
        currentCallId = null
        continueIfActive()
    }

    /** Returns talk time in seconds of our last outgoing call, or null if unknown. */
    private fun readLastCallDuration(): Long? {
        if (!has(Manifest.permission.READ_CALL_LOG)) return null
        return try {
            appContext.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.DURATION),
                "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.TYPE} = ?",
                arrayOf((callStartTime - 10_000).toString(), CallLog.Calls.OUTGOING_TYPE.toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use { cur -> if (cur.moveToFirst()) cur.getLong(0) else null }
        } catch (e: Exception) {
            null
        }
    }

    // ---- Editing the list ----
    fun addEntries(entries: List<NumberParser.Entry>): Int {
        val existing = contacts.map { it.number }.toMutableSet()
        var nextId = (contacts.maxOfOrNull { it.id } ?: 0L) + 1
        var added = 0
        for (e in entries) {
            if (e.number.isBlank() || !existing.add(e.number)) continue
            contacts.add(Contact(id = nextId++, name = e.name, number = e.number, notes = e.notes))
            added++
        }
        if (added > 0) save()
        return added
    }

    fun setStatus(id: Long, status: CallStatus) = update(id) { it.copy(status = status) }

    fun saveDetails(id: Long, name: String, notes: String) =
        update(id) { it.copy(name = name.trim(), notes = notes.trim()) }

    fun delete(id: Long) {
        if (id == currentCallId) { message = "Can't delete a number while it's being called"; return }
        val wasNext = id == nextUpId
        contacts.removeAll { it.id == id }
        save()
        if (wasNext) scheduleNext()
    }

    fun redialUnanswered(): Int {
        val redo = setOf(CallStatus.NO_ANSWER, CallStatus.BUSY, CallStatus.FAILED, CallStatus.CALL_BACK)
        var n = 0
        for (i in contacts.indices) {
            if (contacts[i].status in redo) { contacts[i] = contacts[i].copy(status = CallStatus.PENDING); n++ }
        }
        save()
        return n
    }

    fun resetAll() {
        for (i in contacts.indices) {
            if (contacts[i].id != currentCallId) contacts[i] = contacts[i].copy(status = CallStatus.PENDING)
        }
        save()
    }

    fun clearAll() {
        if (currentCallId != null) { message = "Wait for the current call to finish"; return }
        stop()
        contacts.clear()
        save()
    }

    fun exportCsv(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        fun esc(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val sb = StringBuilder("Name,Number,Status,Attempts,Duration (sec),Last called,Notes\n")
        for (c in contacts) {
            sb.append(
                listOf(
                    esc(c.name), esc(c.number), esc(c.status.label),
                    c.attempts.toString(), c.durationSec.toString(),
                    esc(if (c.lastCalled > 0) fmt.format(Date(c.lastCalled)) else ""),
                    esc(c.notes)
                ).joinToString(",")
            ).append('\n')
        }
        return sb.toString()
    }

    private fun update(id: Long, change: (Contact) -> Contact) {
        val i = contacts.indexOfFirst { it.id == id }
        if (i == -1) return
        contacts[i] = change(contacts[i])
        save()
    }

    private fun save() = store.save(contacts.toList())
}
