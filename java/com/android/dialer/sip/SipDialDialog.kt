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

package com.android.dialer.sip

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.android.dialer.R
import com.android.dialer.expressive.DialerSymbol
import com.android.dialer.expressive.Symbol

@Composable
internal fun SipDialDialog(initialTarget: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val telecom = context.getSystemService(TelecomManager::class.java)
    val settings = remember { runCatching { SipAccounts.load(context) }.getOrDefault(SipSettings()) }
    val accounts = remember(settings) {
        settings.accounts.filter { it.enabled &&
            telecom.getPhoneAccount(SipAccounts.handle(context, it.id))?.isEnabled == true }
    }
    var selectedId by rememberSaveable {
        mutableStateOf(accounts.firstOrNull { it.id == settings.defaultId }?.id ?: accounts.firstOrNull()?.id)
    }
    var input by rememberSaveable { mutableStateOf(initialTarget) }
    var pendingAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAccount by rememberSaveable { mutableStateOf<String?>(null) }

    fun dial(address: String, accountId: String) {
        try {
            telecom.placeCall(SipAccounts.uri(address), Bundle().apply {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, SipAccounts.handle(context, accountId))
            })
            onDismiss()
        } catch (_: RuntimeException) {
            Toast.makeText(context, R.string.sip_call_failed, Toast.LENGTH_LONG).show()
        }
    }

    val requiredPermissions = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.RECORD_AUDIO)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val address = pendingAddress
        val accountId = pendingAccount
        pendingAddress = null
        pendingAccount = null
        if (requiredPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            if (address != null && accountId != null) dial(address, accountId)
        } else {
            val message = if (granted[Manifest.permission.RECORD_AUDIO] == false) R.string.sip_microphone_needed
                else R.string.expressive_permission_denied
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val account = accounts.firstOrNull { it.id == selectedId }
    val address = account?.let { dialAddress(input, it) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Symbol(DialerSymbol.Phone) },
        title = { Text(stringResource(R.string.sip_call)) },
        text = {
            if (accounts.isEmpty()) Text(stringResource(R.string.sip_call_setup_required))
            else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sip_call_target)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true)
                if (accounts.size > 1) {
                    Column(Modifier.selectableGroup()) {
                        Text(stringResource(R.string.sip_call_account), style = MaterialTheme.typography.labelLarge)
                        accounts.forEach {
                            val selected = selectedId == it.id
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                selected, role = Role.RadioButton, onClick = { selectedId = it.id }),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 12.dp))
                                Text(it.name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                } else Text(accounts.single().name, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            if (accounts.isEmpty()) {
                TextButton(onClick = {
                    context.startActivity(Intent(context, SipSettingsActivity::class.java))
                    onDismiss()
                }) { Text(stringResource(R.string.sip_title)) }
            } else TextButton(enabled = address != null, onClick = {
                val target = requireNotNull(address)
                val id = requireNotNull(account).id
                when {
                    isEmergencyNumber(context, target) ->
                        Toast.makeText(context, R.string.sip_emergency_use_phone, Toast.LENGTH_LONG).show()
                    requiredPermissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } ->
                        dial(target, id)
                    else -> {
                        pendingAddress = target
                        pendingAccount = id
                        permission.launch(requiredPermissions)
                    }
                }
            }) { Text(stringResource(R.string.expressive_call)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.expressive_cancel)) } }
    )
}

private fun dialAddress(input: String, account: SipAccount): String? {
    val entered = input.trim()
    val secure = entered.startsWith("sips:", ignoreCase = true)
    val target = when {
        secure -> entered.substring(5)
        entered.startsWith("sip:", ignoreCase = true) -> entered.substring(4)
        else -> entered
    }
    if ('@' in target) {
        val user = target.substringBefore('@')
        val server = target.substringAfter('@')
        val valid = user.isNotEmpty() && server.isNotEmpty() && '@' !in server &&
            target.none { it.isWhitespace() || it in "<>?" }
        return if (valid) target else null
    }
    val local = target.filterNot { it in " -()" }
    return local.takeIf { it.isNotEmpty() && it.all { char -> char in "0123456789+*#" } }
        ?.let { it.replace("#", "%23") + "@${account.host}" }
}

private fun isEmergencyNumber(context: Context, address: String): Boolean {
    val user = address.substringBefore('@').removePrefix("sips:")
    if (user.isEmpty() || user.any { it !in "0123456789+*#" }) return false
    return runCatching { context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(user) }
        .getOrDefault(false)
}
