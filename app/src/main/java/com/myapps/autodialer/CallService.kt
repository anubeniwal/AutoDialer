package com.myapps.autodialer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

@Suppress("DEPRECATION")
val Call.stateNow: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) details.state else state

/** The calls currently on the phone, shared with the screens. */
object CallHub {
    val calls = mutableStateListOf<Call>()
    var version by mutableIntStateOf(0) // bumped on every change so the screen redraws
    var audio by mutableStateOf<CallAudioState?>(null)
    var service: CallService? = null

    @Suppress("DEPRECATION")
    fun setRoute(route: Int) { service?.setAudioRoute(route) }

    /** The call the screen should show: a ringing one first, then the newest not on hold. */
    fun primary(): Call? =
        calls.firstOrNull { it.stateNow == Call.STATE_RINGING }
            ?: calls.lastOrNull { it.stateNow != Call.STATE_HOLDING }
            ?: calls.lastOrNull()

    fun answer() { primary()?.answer(VideoProfile.STATE_AUDIO_ONLY) }

    fun hangUp() {
        val call = primary() ?: return
        if (call.stateNow == Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
    }
}

/** Android sends every call here while Auto Dialer is the default phone app. */
class CallService : InCallService() {
    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            CallHub.version++
            DialerController.onCallState(call, state)
            refreshNotification()
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) { CallHub.version++ }
    }

    override fun onCreate() {
        super.onCreate()
        CallHub.service = this
        DialerController.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Calls", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null) }
        )
    }

    override fun onDestroy() {
        CallHub.service = null
        CallHub.calls.clear()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        CallHub.calls.add(call)
        call.registerCallback(callback)
        DialerController.onCallAdded(call)
        refreshNotification()
        startActivity(Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        CallHub.calls.remove(call)
        CallHub.version++
        DialerController.onCallRemoved(call)
        refreshNotification()
    }

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(audioState: CallAudioState) { CallHub.audio = audioState }

    private fun refreshNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        val call = CallHub.primary() ?: return manager.cancel(NOTIFICATION_ID)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, CallActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val ringing = call.stateNow == Call.STATE_RINGING
        val title = when (call.stateNow) {
            Call.STATE_RINGING -> "Incoming call"
            Call.STATE_ACTIVE -> "Call picked up"
            else -> "Call in progress"
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(title)
            .setContentText(call.details.handle?.schemeSpecificPart ?: "Unknown number")
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setContentIntent(open)
        if (ringing) {
            builder.setFullScreenIntent(open, true)
            builder.addAction(action("Answer", CallActionReceiver.ANSWER, 1))
        }
        builder.addAction(action(if (ringing) "Decline" else "Hang up", CallActionReceiver.HANG_UP, 2))
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun action(label: String, name: String, code: Int): Notification.Action {
        val intent = Intent(this, CallActionReceiver::class.java).setAction(name)
        val pending = PendingIntent.getBroadcast(this, code, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null, label, pending).build()
    }

    private companion object {
        const val CHANNEL = "calls"
        const val NOTIFICATION_ID = 1
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ANSWER -> CallHub.answer()
            HANG_UP -> CallHub.hangUp()
        }
    }

    companion object {
        const val ANSWER = "com.myapps.autodialer.ANSWER"
        const val HANG_UP = "com.myapps.autodialer.HANG_UP"
    }
}
