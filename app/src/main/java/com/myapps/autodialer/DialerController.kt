package com.myapps.autodialer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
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

    private lateinit var appContext: Context
    private lateinit var store: ContactStore
    private val handler = Handler(Looper.getMainLooper())
    private var initialized = false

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
    var isDefaultDialer by mutableStateOf(false)
        private set
    var ringTimeoutSeconds by mutableIntStateOf(30)
        private set
    var totalRounds by mutableIntStateOf(1)
        private set
    var round by mutableIntStateOf(1)
        private set
    /** Contact to show the "likely blocked" prompt for. */
    var blockedPromptId by mutableStateOf<Long?>(null)

    private var activeCall: Call? = null
    private var dialedAt = 0L
    private var connectedAt = 0L
    private var timedOut = false

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        store = ContactStore(appContext)
        val saved = store.load().map {
            if (it.status == CallStatus.CALLING) it.copy(status = CallStatus.PENDING) else it
        }
        contacts.addAll(saved)
        delaySeconds = store.loadDelay()
        ringTimeoutSeconds = store.loadRingTimeout()
        totalRounds = store.loadRounds()
        initialized = true
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    fun refreshPermissions() {
        permissionsOk = has(Manifest.permission.CALL_PHONE) && has(Manifest.permission.READ_PHONE_STATE)
        val telecom = appContext.getSystemService(TelecomManager::class.java)
        isDefaultDialer = telecom?.defaultDialerPackage == appContext.packageName
    }

    private fun ready(): Boolean {
        refreshPermissions()
        message = when {
            !permissionsOk -> "Please allow the Phone permissions first"
            !isDefaultDialer -> "Please set Auto Dialer as your default phone app first"
            else -> return true
        }
        return false
    }

    // ---- Following the call (reported by CallService) ----
    fun onCallAdded(call: Call) {
        val id = currentCallId ?: return
        if (activeCall != null || call.stateNow == Call.STATE_RINGING) return
        val wanted = contacts.firstOrNull { it.id == id }?.number ?: return
        val actual = call.details.handle?.schemeSpecificPart
        if (actual != null &&
            actual.filter(Char::isDigit).takeLast(7) != wanted.filter(Char::isDigit).takeLast(7)
        ) return
        activeCall = call
        handler.removeCallbacks(watchdog)
        onCallState(call, call.stateNow)
    }

    fun onCallState(call: Call, state: Int) {
        if (call !== activeCall) return
        when (state) {
            Call.STATE_DIALING -> if (dialedAt == 0L) {
                dialedAt = SystemClock.elapsedRealtime()
                handler.postDelayed(ringTimeout, ringTimeoutSeconds * 1000L)
            }
            Call.STATE_ACTIVE -> if (connectedAt == 0L) {
                connectedAt = SystemClock.elapsedRealtime()
                handler.removeCallbacks(ringTimeout)
                currentCallId?.let { id ->
                    update(id) {
                        if (it.status == CallStatus.CALLING) it.copy(status = CallStatus.ANSWERED, quickDrops = 0)
                        else it.copy(quickDrops = 0)
                    }
                }
                alertPickedUp()
            }
            Call.STATE_DISCONNECTED -> finishCall(call)
        }
    }

    fun onCallRemoved(call: Call) = finishCall(call)

    private val ringTimeout = Runnable {
        if (connectedAt == 0L) {
            timedOut = true
            activeCall?.disconnect()
        }
    }

    /** Speaker on, three beeps and a vibration. */
    private fun alertPickedUp() {
        CallHub.setRoute(CallAudioState.ROUTE_SPEAKER)
        message = "Call picked up!"
        try {
            val tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, ToneGenerator.MAX_VOLUME)
            for (i in 0..2) handler.postDelayed({ tone.startTone(ToneGenerator.TONE_PROP_BEEP, 250) }, 300L + i * 500L)
            handler.postDelayed({ tone.release() }, 2_500L)
        } catch (e: RuntimeException) {
            // Some phones refuse a tone during calls; the vibration and screen alert still happen.
        }
        @Suppress("DEPRECATION")
        appContext.getSystemService(Vibrator::class.java)
            ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400), -1))
    }

    // ---- Controls ----
    fun start() {
        if (!ready()) return
        round = 1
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
        if (!ready()) return
        if (currentCallId != null) { message = "Wait for the current call to finish"; return }
        val c = contacts.firstOrNull { it.id == id } ?: return
        cancelCountdown()
        placeCall(c)
    }

    fun setDelay(seconds: Int) {
        delaySeconds = seconds.coerceIn(0, 120)
        store.saveDelay(delaySeconds)
    }

    fun setRingTimeout(seconds: Int) {
        ringTimeoutSeconds = seconds.coerceIn(5, 60)
        store.saveRingTimeout(ringTimeoutSeconds)
    }

    fun changeRounds(rounds: Int) {
        totalRounds = rounds.coerceIn(1, 10)
        store.saveRounds(totalRounds)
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
        var next = findNextPending()
        if (next == null && round < totalRounds && requeueUnanswered() > 0) {
            round++
            next = findNextPending()
        }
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
            if (CallHub.calls.isNotEmpty()) { handler.postDelayed(this, 1000); return }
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
        if (!ready()) { stop(); return }
        currentCallId = c.id
        activeCall = null
        dialedAt = 0L
        connectedAt = 0L
        timedOut = false
        update(c.id) { it.copy(status = CallStatus.CALLING, attempts = it.attempts + 1, lastCalled = System.currentTimeMillis()) }

        val uri = Uri.fromParts("tel", c.number, null)
        try {
            appContext.getSystemService(TelecomManager::class.java).placeCall(uri, Bundle())
        } catch (e: Exception) {
            update(c.id) { it.copy(status = CallStatus.FAILED) }
            currentCallId = null
            message = "Could not call ${c.number}"
            continueIfActive()
            return
        }
        handler.postDelayed(watchdog, CALL_START_TIMEOUT_MS)
    }

    private fun finishCall(call: Call) {
        if (call !== activeCall) return
        val id = currentCallId ?: return
        activeCall = null
        handler.removeCallbacks(ringTimeout)
        handler.removeCallbacks(watchdog)

        val now = SystemClock.elapsedRealtime()
        val end = when (call.details.disconnectCause?.code) {
            DisconnectCause.LOCAL, DisconnectCause.CANCELED -> CallRules.End.LOCAL
            DisconnectCause.BUSY -> CallRules.End.BUSY
            DisconnectCause.ERROR, DisconnectCause.RESTRICTED -> CallRules.End.ERROR
            else -> CallRules.End.OTHER
        }
        val outcome = CallRules.classify(
            connected = connectedAt > 0,
            timedOut = timedOut,
            dialed = dialedAt > 0,
            ringMillis = if (dialedAt > 0) now - dialedAt else 0L,
            end = end
        )
        val result = CallStatus.valueOf(outcome.name)
        update(id) { c ->
            c.copy(
                // If you already marked a result during the call, keep yours.
                status = if (c.status == CallStatus.CALLING) result else c.status,
                durationSec = if (connectedAt > 0) (now - connectedAt) / 1000 else c.durationSec,
                quickDrops = when {
                    outcome == CallRules.Outcome.LIKELY_BLOCKED -> c.quickDrops + 1
                    connectedAt > 0 || timedOut -> 0
                    else -> c.quickDrops
                }
            )
        }
        if (outcome == CallRules.Outcome.LIKELY_BLOCKED) blockedPromptId = id
        currentCallId = null
        continueIfActive()
    }

    private fun requeue(statuses: Set<CallStatus>): Int {
        var n = 0
        for (i in contacts.indices) {
            if (contacts[i].status in statuses) { contacts[i] = contacts[i].copy(status = CallStatus.PENDING); n++ }
        }
        save()
        return n
    }

    /** Numbers to try again in the next round. Answered, skipped and wrong numbers are left out. */
    private fun requeueUnanswered() = requeue(
        setOf(CallStatus.NO_ANSWER, CallStatus.BUSY, CallStatus.FAILED, CallStatus.CALLED, CallStatus.LIKELY_BLOCKED)
    )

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

    fun redialUnanswered(): Int = requeue(
        setOf(CallStatus.NO_ANSWER, CallStatus.BUSY, CallStatus.FAILED, CallStatus.CALL_BACK, CallStatus.LIKELY_BLOCKED)
    )

    fun resetAll() {
        for (i in contacts.indices) {
            if (contacts[i].id != currentCallId) contacts[i] = contacts[i].copy(status = CallStatus.PENDING, quickDrops = 0)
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
