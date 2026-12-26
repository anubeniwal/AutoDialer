package com.myapps.autodialer

import android.annotation.SuppressLint
import android.os.Bundle
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The screen shown during incoming and outgoing calls. */
class CallActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { CallScreen(onDone = { finish() }) }
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun CallScreen(onDone: () -> Unit) {
    CallHub.version // redraw when the call changes
    val call = CallHub.primary()
    LaunchedEffect(call == null) { if (call == null) onDone() }
    if (call == null) return

    val context = LocalContext.current
    val state = call.stateNow
    val number = call.details.handle?.schemeSpecificPart ?: "Unknown number"
    val name = DialerController.contacts
        .firstOrNull { it.number.takeLast(10) == number.filter(Char::isDigit).takeLast(10) }?.name.orEmpty()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            when (state) {
                Call.STATE_RINGING -> "Incoming call"
                Call.STATE_ACTIVE -> "✅ PICKED UP"
                Call.STATE_HOLDING -> "On hold"
                Call.STATE_DISCONNECTED -> "Call ended"
                else -> "Calling…"
            },
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = if (state == Call.STATE_ACTIVE) Color(0xFF43A047) else MaterialTheme.colorScheme.onSurface
        )
        if (name.isNotBlank()) Text(name, style = MaterialTheme.typography.titleLarge)
        Text(number, style = MaterialTheme.typography.titleMedium)

        // Dual SIM set to "Ask every time"
        if (state == Call.STATE_SELECT_PHONE_ACCOUNT) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            telecom.callCapablePhoneAccounts.forEach { handle ->
                Button(onClick = { call.phoneAccountSelected(handle, false) }) {
                    Text("Use ${telecom.getPhoneAccount(handle)?.label ?: "SIM"}")
                }
            }
        }

        if (state == Call.STATE_HOLDING) Button(onClick = { call.unhold() }) { Text("Resume call") }

        if (state == Call.STATE_ACTIVE) {
            val speaker = CallHub.audio?.route == CallAudioState.ROUTE_SPEAKER
            val muted = CallHub.audio?.isMuted == true
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = {
                    CallHub.setRoute(
                        if (speaker) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_SPEAKER
                    )
                }) { Text(if (speaker) "Speaker off" else "Speaker on") }
                OutlinedButton(onClick = { CallHub.service?.setMuted(!muted) }) {
                    Text(if (muted) "Unmute" else "Mute")
                }
            }
            // Keypad for phone menus
            listOf("123", "456", "789", "*0#").forEach { keys ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    keys.forEach { key ->
                        OutlinedButton(onClick = { call.playDtmfTone(key); call.stopDtmfTone() }) {
                            Text(key.toString())
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state == Call.STATE_RINGING) Button(onClick = { CallHub.answer() }) { Text("Answer") }
            Button(
                onClick = { CallHub.hangUp() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) { Text(if (state == Call.STATE_RINGING) "Decline" else "Hang up") }
        }
    }
}
