package com.myapps.autodialer

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.os.Build
import android.telecom.TelecomManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private val neededPermissions = arrayOf(
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_PHONE_STATE
    ) + if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()

    /** Number sent by another app ("dial this"), if any. */
    private var dialRequest by mutableStateOf<String?>(null)

    private val roleLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            DialerController.refreshPermissions()
        }

    private fun requestDefaultDialer() {
        val intent = if (Build.VERSION.SDK_INT >= 29) {
            getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_DIALER)
        } else {
            Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER)
                .putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
        }
        roleLauncher.launch(intent)
    }

    private fun readDialIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_DIAL) dialRequest = intent.data?.schemeSpecificPart ?: ""
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readDialIntent(intent)
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            DialerController.refreshPermissions()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DialerController.init(this)
        DialerController.refreshPermissions()
        if (!DialerController.permissionsOk) permissionLauncher.launch(neededPermissions)

        readDialIntent(intent)

        setContent {
            val scheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = scheme) {
                AutoDialerScreen(
                    onRequestPermissions = { permissionLauncher.launch(neededPermissions) },
                    onBecomeDialer = { requestDefaultDialer() },
                    onDial = { dialRequest = "" },
                    onOpenSettings = {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(Uri.fromParts("package", packageName, null))
                        )
                    }
                )
                dialRequest?.let { DialDialog(it, onDismiss = { dialRequest = null }) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DialerController.refreshPermissions()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoDialerScreen(
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onBecomeDialer: () -> Unit,
    onDial: () -> Unit
) {
    val c = DialerController
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var showPaste by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<Long?>(null) }

    val msg = c.message
    LaunchedEffect(msg) {
        if (msg != null) {
            snackbar.showSnackbar(msg)
            if (c.message == msg) c.message = null
        }
    }

    // Import a CSV file
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = try {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            } catch (e: Exception) { "" }
            val n = c.addEntries(NumberParser.parseCsv(text))
            c.message = if (n > 0) "Added $n numbers" else "No new numbers found in that file"
        }
    }

    // Pick one contact from the phone book
    val contactLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data ?: return@rememberLauncherForActivityResult
        try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )?.use { cur ->
                if (cur.moveToFirst()) {
                    val name = cur.getString(0) ?: ""
                    val number = NumberParser.clean(cur.getString(1) ?: "")
                    val n = c.addEntries(listOf(NumberParser.Entry(name, number)))
                    c.message = if (n > 0) "Added $name" else "That number is already in the list"
                }
            }
        } catch (e: Exception) {
            c.message = "Couldn't read that contact"
        }
    }

    // Save results as a CSV file
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { it.write(c.exportCsv().toByteArray()) }
                c.message = "Results exported"
            } catch (e: Exception) {
                c.message = "Export failed"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Auto Dialer") },
                actions = {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("Dial a number") }, onClick = {
                            menuOpen = false; onDial()
                        })
                        DropdownMenuItem(text = { Text("Redial unanswered") }, onClick = {
                            menuOpen = false
                            val n = c.redialUnanswered()
                            c.message = "$n numbers set back to Pending"
                        })
                        DropdownMenuItem(text = { Text("Reset all to Pending") }, onClick = {
                            menuOpen = false; c.resetAll()
                        })
                        DropdownMenuItem(text = { Text("Export results (CSV)") }, onClick = {
                            menuOpen = false; exportLauncher.launch("call_results.csv")
                        })
                        DropdownMenuItem(text = { Text("Clear all numbers") }, onClick = {
                            menuOpen = false; showClearConfirm = true
                        })
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { ControlCard(onRequestPermissions, onOpenSettings, onBecomeDialer) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showPaste = true }, modifier = Modifier.weight(1f)) { Text("Paste") }
                    OutlinedButton(onClick = { csvLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) { Text("CSV file") }
                    OutlinedButton(
                        onClick = {
                            contactLauncher.launch(
                                Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Contact") }
                }
            }
            if (c.contacts.isEmpty()) {
                item {
                    Text(
                        "No numbers yet. Tap Paste, CSV file or Contact to add some.",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            items(c.contacts, key = { it.id }) { contact ->
                ContactRow(
                    contact = contact,
                    highlighted = contact.id == c.currentCallId || contact.id == c.nextUpId,
                    onClick = { editingId = contact.id }
                )
            }
        }
    }

    c.blockedPromptId?.let { id ->
        c.contacts.firstOrNull { it.id == id }?.let { contact ->
            AlertDialog(
                onDismissRequest = { c.blockedPromptId = null },
                title = { Text("Likely blocked") },
                text = {
                    Text(
                        "The call to ${contact.displayName()} rang only briefly and was disconnected. " +
                            "You may be blocked. The number could also be busy or unreachable."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { c.blockedPromptId = null }) { Text("Keep trying") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        c.setStatus(id, CallStatus.SKIPPED)
                        c.blockedPromptId = null
                    }) { Text("Stop calling it") }
                }
            )
        }
    }

    if (showPaste) PasteDialog(onDismiss = { showPaste = false })

    editingId?.let { id ->
        val contact = c.contacts.firstOrNull { it.id == id }
        if (contact != null) {
            ContactDialog(contact, onDismiss = { editingId = null })
        } else {
            editingId = null
        }
        Unit
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear all numbers?") },
            text = { Text("This removes every number, result and note from the list.") },
            confirmButton = { TextButton(onClick = { c.clearAll(); showClearConfirm = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
fun ControlCard(
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onBecomeDialer: () -> Unit
) {
    val c = DialerController
    val total = c.contacts.size
    val pending = c.contacts.count { it.status == CallStatus.PENDING }
    val answered = c.contacts.count { it.status == CallStatus.ANSWERED }
    fun nameOf(id: Long?) = c.contacts.firstOrNull { it.id == id }?.displayName() ?: ""

    val statusText = when {
        c.currentCallId != null -> "📞 Calling ${nameOf(c.currentCallId)}"
        c.nextUpId != null -> "⏳ Next call in ${c.countdown}s: ${nameOf(c.nextUpId)}"
        c.isRunning && c.isPaused -> "⏸ Paused"
        else -> "Stopped"
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$total numbers • $pending pending • $answered answered", style = MaterialTheme.typography.titleSmall)
            Text(statusText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            if (c.isRunning && c.totalRounds > 1) Text("Round ${c.round} of ${c.totalRounds}")

            Text("Hang up if not answered after: ${c.ringTimeoutSeconds} sec")
            Slider(
                value = c.ringTimeoutSeconds.toFloat(),
                onValueChange = { c.setRingTimeout(it.roundToInt()) },
                valueRange = 5f..60f,
                steps = 54
            )

            Text("Times to run the list: ${c.totalRounds}")
            Slider(
                value = c.totalRounds.toFloat(),
                onValueChange = { c.changeRounds(it.roundToInt()) },
                valueRange = 1f..10f,
                steps = 8
            )

            Text("Delay between calls: ${c.delaySeconds} sec")
            Slider(
                value = c.delaySeconds.toFloat(),
                onValueChange = { c.setDelay(it.roundToInt()) },
                valueRange = 0f..60f,
                steps = 59
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!c.isRunning) {
                    Button(onClick = { c.start() }, modifier = Modifier.weight(1f)) { Text("Start") }
                } else {
                    if (c.isPaused) {
                        Button(onClick = { c.resume() }, modifier = Modifier.weight(1f)) { Text("Resume") }
                    } else {
                        Button(onClick = { c.pause() }, modifier = Modifier.weight(1f)) { Text("Pause") }
                    }
                    OutlinedButton(onClick = { c.stop() }, modifier = Modifier.weight(1f)) { Text("Stop") }
                }
                if (c.nextUpId != null) {
                    OutlinedButton(onClick = { c.skipNext() }, modifier = Modifier.weight(1f)) { Text("Skip") }
                }
            }

            if (!c.isDefaultDialer) {
                Text(
                    "Auto Dialer must be your default phone app to know when a call is picked up.",
                    color = MaterialTheme.colorScheme.error
                )
                Button(onClick = onBecomeDialer) { Text("Set as default phone app") }
            }

            if (!c.permissionsOk) {
                Text(
                    "Phone permissions are needed to make calls automatically.",
                    color = MaterialTheme.colorScheme.error
                )
                Row {
                    TextButton(onClick = onRequestPermissions) { Text("Grant permissions") }
                    TextButton(onClick = onOpenSettings) { Text("Open app settings") }
                }
            }
        }
    }
}

@Composable
fun ContactRow(contact: Contact, highlighted: Boolean, onClick: () -> Unit) {
    val colors = if (highlighted)
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    else CardDefaults.cardColors()

    Card(onClick = onClick, colors = colors, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(contact.displayName(), fontWeight = FontWeight.SemiBold)
                if (contact.name.isNotBlank()) Text(contact.number, style = MaterialTheme.typography.bodyMedium)
                if (contact.notes.isNotBlank()) {
                    Text(
                        "📝 ${contact.notes}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (contact.quickDrops > 0) {
                    Text(
                        "⚠ Likely blocked (dropped quickly ${contact.quickDrops}×)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (contact.attempts > 0) {
                    val dur = if (contact.durationSec > 0) " • talk time ${formatDuration(contact.durationSec)}" else ""
                    Text("Attempts: ${contact.attempts}$dur", style = MaterialTheme.typography.bodySmall)
                }
            }
            StatusChip(contact.status)
        }
    }
}

@Composable
fun StatusChip(status: CallStatus) {
    Surface(color = Color(status.color), shape = RoundedCornerShape(50)) {
        Text(
            status.label,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun PasteDialog(onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste numbers") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 6,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("One per line, e.g.\n9876543210\nRavi, 9123456789\n+91 98765 43210") }
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val n = DialerController.addEntries(NumberParser.parseText(text))
                DialerController.message = if (n > 0) "Added $n numbers" else "No new valid numbers found"
                onDismiss()
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactDialog(contact: Contact, onDismiss: () -> Unit) {
    val c = DialerController
    var name by remember(contact.id) { mutableStateOf(contact.name) }
    var notes by remember(contact.id) { mutableStateOf(contact.notes) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(contact.number) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("Name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes, onValueChange = { notes = it },
                    label = { Text("Notes") }, minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Mark result", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CallStatus.entries.filter { it != CallStatus.CALLING }.forEach { s ->
                        FilterChip(
                            selected = contact.status == s,
                            onClick = { c.setStatus(contact.id, s) },
                            label = { Text(s.label) }
                        )
                    }
                }
                Text(
                    "Attempts: ${contact.attempts}" +
                        if (contact.durationSec > 0) " • last talk time ${formatDuration(contact.durationSec)}" else "",
                    style = MaterialTheme.typography.bodySmall
                )
                Row {
                    TextButton(onClick = {
                        c.saveDetails(contact.id, name, notes)
                        c.callNow(contact.id)
                        onDismiss()
                    }) { Text("Call now") }
                    TextButton(
                        onClick = { c.delete(contact.id); onDismiss() },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Delete") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { c.saveDetails(contact.id, name, notes); onDismiss() }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

fun formatDuration(sec: Long): String = "%d:%02d".format(sec / 60, sec % 60)

@SuppressLint("MissingPermission")
@Composable
fun DialDialog(initial: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var number by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dial a number") },
        text = {
            OutlinedTextField(value = number, onValueChange = { number = it }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    context.getSystemService(TelecomManager::class.java)
                        .placeCall(Uri.fromParts("tel", number.trim(), null), Bundle())
                } catch (e: SecurityException) {
                    DialerController.message = "Please allow the Phone permissions first"
                }
                onDismiss()
            }, enabled = number.isNotBlank()) { Text("Call") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
