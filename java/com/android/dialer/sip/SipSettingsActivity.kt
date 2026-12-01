/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.android.dialer.sip

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import com.android.dialer.R
import com.android.dialer.expressive.DialerExpressiveTheme
import com.android.dialer.expressive.DialerSymbol
import com.android.dialer.expressive.Symbol
import com.android.dialer.expressive.dialerGroupedShape
import org.linphone.core.RegistrationState
import java.util.UUID

class SipSettingsActivity : ComponentActivity() {
    private var settings by mutableStateOf<SipSettings?>(null)
    private var telecomEnabled by mutableStateOf<Set<String>>(emptySet())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DialerExpressiveTheme { SettingsScreen() } }
    }

    override fun onResume() {
        super.onResume()
        try {
            val current = SipAccounts.load(this)
            settings = current
            SipRegistrationService.sync(this, current)
            updateTelecomState(current)
        } catch (_: Exception) {
            showError()
        }
    }

    private fun save(updated: SipSettings): Boolean {
        val previous = settings
        try {
            SipAccounts.save(this, updated)
        } catch (_: Exception) {
            showError()
            return false
        }
        settings = updated
        try {
            SipRegistrationService.sync(this, updated, previous)
            updateTelecomState(updated)
        } catch (_: Exception) {
            showError()
        }
        return true
    }

    private fun updateTelecomState(settings: SipSettings) {
        val telecom = getSystemService(TelecomManager::class.java)
        telecomEnabled = settings.accounts.filter {
            it.enabled && telecom.getPhoneAccount(SipAccounts.handle(this, it.id))?.isEnabled == true
        }.map { it.id }.toSet()
    }

    private fun showError() = Toast.makeText(this, R.string.sip_settings_failed, Toast.LENGTH_LONG).show()

    @Composable
    private fun SettingsScreen() {
        val registration by SipEngine.status.collectAsState()
        var editingId by rememberSaveable { mutableStateOf<String?>(null) }
        val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) settings?.let { save(it.copy(receiveCalls = true)) }
            else Toast.makeText(this, R.string.sip_microphone_needed, Toast.LENGTH_LONG).show()
        }
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(stringResource(R.string.sip_title)) }, navigationIcon = {
                    IconButton(onClick = { finish() }) {
                        Symbol(DialerSymbol.Back, stringResource(R.string.expressive_back))
                    }
                })
            },
            floatingActionButton = {
                if (settings != null) ExtendedFloatingActionButton(
                    text = { Text(stringResource(R.string.sip_add_account)) },
                    icon = { Symbol(DialerSymbol.Add) },
                    onClick = { editingId = "" }
                )
            }
        ) { padding ->
            val current = settings
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (current == null) {
                    item { Text(stringResource(R.string.sip_settings_failed)) }
                    return@LazyColumn
                }
                item {
                    SipSettingsRow(
                        title = stringResource(R.string.sip_receive_calls),
                        summary = stringResource(R.string.sip_receive_calls_summary),
                        icon = DialerSymbol.Bell,
                        first = true,
                        last = false,
                        onClick = {
                            if (current.receiveCalls ||
                                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                save(current.copy(receiveCalls = !current.receiveCalls))
                            } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        trailing = { Switch(checked = current.receiveCalls, onCheckedChange = null) }
                    )
                }
                item {
                    SipSettingsRow(
                        title = stringResource(R.string.sip_android_accounts),
                        summary = stringResource(R.string.sip_android_accounts_summary),
                        icon = DialerSymbol.Settings,
                        first = false,
                        last = true,
                        onClick = {
                            try {
                                startActivity(Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS))
                            } catch (_: RuntimeException) {
                                showError()
                            }
                        }
                    )
                }
                if (current.accounts.isEmpty()) {
                    item {
                        Text(stringResource(R.string.sip_empty), Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    item { Spacer(Modifier.height(12.dp)) }
                }
                itemsIndexed(current.accounts, key = { _, account -> account.id }) { index, account ->
                    val status = when {
                        !account.enabled -> R.string.sip_disabled
                        account.id !in telecomEnabled -> R.string.sip_telecom_disabled
                        registration[account.id] == RegistrationState.Ok ||
                            registration[account.id] == RegistrationState.Refreshing ->
                            R.string.sip_registered
                        registration[account.id] == RegistrationState.Failed -> R.string.sip_registration_failed
                        registration[account.id] == RegistrationState.Progress -> R.string.sip_registering
                        current.receiveCalls -> R.string.sip_registration_stopped
                        else -> R.string.sip_ready
                    }
                    val enableLabel = stringResource(R.string.sip_account_enabled, account.name)
                    SipSettingsRow(
                        title = account.name,
                        summary = buildString {
                            append(account.address)
                            append(" · ")
                            append(getString(status))
                            if (current.defaultId == account.id) {
                                append("\n")
                                append(getString(R.string.sip_default))
                            }
                        },
                        icon = DialerSymbol.Phone,
                        first = index == 0,
                        last = index == current.accounts.lastIndex,
                        onClick = { editingId = account.id },
                        trailing = {
                            Switch(account.enabled, onCheckedChange = { checked ->
                                save(current.copy(accounts = current.accounts.map {
                                    if (it.id == account.id) it.copy(enabled = checked) else it
                                }))
                            }, modifier = Modifier.semantics { contentDescription = enableLabel })
                        }
                    )
                }
            }
        }
        val id = editingId
        val current = settings
        if (id != null && current != null) {
            val original = current.accounts.firstOrNull { it.id == id }
            SipAccountEditor(
                original, wasDefault = original != null && current.defaultId == id,
                onDismiss = { editingId = null },
                onSave = { account, default ->
                    val accounts = if (original == null) current.accounts + account
                    else current.accounts.map { if (it.id == account.id) account else it }
                    val defaultId = if (default) account.id else current.defaultId?.takeUnless { it == account.id }
                    if (save(current.copy(accounts = accounts, defaultId = defaultId))) editingId = null
                },
                onDelete = {
                    if (save(current.copy(
                        accounts = current.accounts.filterNot { it.id == id },
                        defaultId = current.defaultId?.takeUnless { it == id }
                    ))) editingId = null
                }
            )
        }
    }
}

@Composable
private fun SipSettingsRow(
    title: String,
    summary: String,
    icon: DialerSymbol,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    Surface(onClick = onClick, shape = dialerGroupedShape(first, last),
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
        ListItem(
            headlineContent = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized) },
            supportingContent = { Text(summary) },
            leadingContent = {
                Surface(Modifier.size(44.dp), shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                    Box(contentAlignment = Alignment.Center) { Symbol(icon) }
                }
            },
            trailingContent = trailing,
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        )
    }
}

@Composable
private fun SipAccountEditor(
    original: SipAccount?,
    wasDefault: Boolean,
    onDismiss: () -> Unit,
    onSave: (SipAccount, Boolean) -> Unit,
    onDelete: () -> Unit
) {
    var label by rememberSaveable { mutableStateOf(original?.label.orEmpty()) }
    var username by rememberSaveable { mutableStateOf(original?.username.orEmpty()) }
    var password by remember { mutableStateOf(original?.password.orEmpty()) }
    var host by rememberSaveable { mutableStateOf(original?.host.orEmpty()) }
    var transport by rememberSaveable { mutableStateOf(original?.transport ?: SipTransport.TLS) }
    var port by rememberSaveable { mutableStateOf((original?.port ?: transport.port).toString()) }
    var proxy by rememberSaveable { mutableStateOf(original?.proxy.orEmpty()) }
    var default by rememberSaveable { mutableStateOf(wasDefault) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val serverName = host.trim()
    val serverValid = serverName.isNotEmpty() && serverName.none { it.isWhitespace() || it in "/@;?" } &&
        (':' !in serverName || serverName.startsWith('[') && serverName.endsWith(']'))
    val portNumber = port.toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (original == null) R.string.sip_add_account else R.string.sip_edit_account)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SipTextField(label, { label = it }, R.string.sip_label)
                SipTextField(username, { username = it }, R.string.sip_username, KeyboardType.Email)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.sip_password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation())
                SipTextField(host, { host = it }, R.string.sip_host, KeyboardType.Uri)
                Text(stringResource(R.string.sip_transport), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SipTransport.entries.forEach { option ->
                        FilterChip(selected = transport == option, onClick = {
                            if (port.toIntOrNull() == transport.port) port = option.port.toString()
                            transport = option
                        }, label = { Text(option.name) })
                    }
                }
                SipTextField(port, { port = it.filter(Char::isDigit).take(5) }, R.string.sip_port, KeyboardType.Number)
                SipTextField(proxy, { proxy = it }, R.string.sip_proxy, KeyboardType.Uri)
                HorizontalDivider()
                ListItem(headlineContent = { Text(stringResource(R.string.sip_set_default)) },
                    trailingContent = { Switch(default, { default = it }) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                if (original != null) TextButton(onClick = { confirmDelete = true }) {
                    Text(stringResource(R.string.expressive_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = username.isNotBlank() && username.trim().none { it.isWhitespace() || it in "@<>" } &&
                    serverValid && portNumber in 1..65535,
                onClick = {
                    onSave(SipAccount(original?.id ?: UUID.randomUUID().toString(), label.trim(),
                        username.trim(), password, serverName, requireNotNull(portNumber), transport,
                        proxy.trim(), original?.enabled ?: true), default)
                }
            ) { Text(stringResource(R.string.expressive_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.expressive_cancel)) } }
    )
    if (confirmDelete && original != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.sip_remove_account)) },
        text = { Text(stringResource(R.string.sip_remove_account_detail, original.name)) },
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.expressive_delete)) } },
        dismissButton = {
            TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.expressive_cancel)) }
        }
    )
}

@Composable
private fun SipTextField(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(label)) }, keyboardOptions = KeyboardOptions(keyboardType = keyboardType))
}
