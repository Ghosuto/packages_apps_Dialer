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
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class SipTransport(val port: Int) { TLS(5061), TCP(5060), UDP(5060) }

internal data class SipAccount(
    val id: String,
    val label: String,
    val username: String,
    val password: String,
    val host: String,
    val port: Int,
    val transport: SipTransport,
    val proxy: String,
    val enabled: Boolean
) {
    val address: String get() = "$username@$host"
    val name: String get() = label.ifBlank { address }
}

internal data class SipSettings(
    val accounts: List<SipAccount> = emptyList(),
    val defaultId: String? = null,
    val receiveCalls: Boolean = false
)

internal object SipAccounts {
    private const val KEY_ALIAS = "dialer.sip.accounts"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12

    @Synchronized
    fun load(context: Context): SipSettings {
        val file = storage(context)
        val data = try {
            file.readFully()
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return SipSettings()
        }
        val cipher = Cipher.getInstance(CIPHER).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_SIZE))
        }
        val settings = JSONObject(cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE).decodeToString())
        val accounts = settings.getJSONArray("accounts")
        return SipSettings(
            List(accounts.length()) { index ->
                val account = accounts.getJSONObject(index)
                SipAccount(
                    account.getString("id"), account.getString("label"), account.getString("username"),
                    account.getString("password"), account.getString("host"), account.getInt("port"),
                    SipTransport.valueOf(account.getString("transport")), account.getString("proxy"),
                    account.getBoolean("enabled")
                )
            },
            settings.optString("defaultId").takeIf { it.isNotEmpty() },
            settings.getBoolean("receiveCalls")
        )
    }

    @Synchronized
    fun save(context: Context, settings: SipSettings) {
        val accounts = JSONArray()
        settings.accounts.forEach { account ->
            accounts.put(JSONObject().put("id", account.id).put("label", account.label)
                .put("username", account.username).put("password", account.password)
                .put("host", account.host).put("port", account.port)
                .put("transport", account.transport.name).put("proxy", account.proxy)
                .put("enabled", account.enabled))
        }
        val contents = JSONObject().put("accounts", accounts)
            .put("defaultId", settings.defaultId.orEmpty()).put("receiveCalls", settings.receiveCalls)
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val file = storage(context)
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(cipher.doFinal(contents.toString().encodeToByteArray()))
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun handle(context: Context, id: String) = PhoneAccountHandle(
        ComponentName(context, SipConnectionService::class.java), id
    )

    fun uri(address: String): Uri {
        val scheme = when {
            address.startsWith("sips:", ignoreCase = true) -> "sips"
            else -> PhoneAccount.SCHEME_SIP
        }
        val schemeSpecificPart = if (address.startsWith("sip:", ignoreCase = true)) {
            address.substring(4)
        } else if (address.startsWith("sips:", ignoreCase = true)) {
            address.substring(5)
        } else address
        return Uri.fromParts(scheme, schemeSpecificPart, null)
    }

    fun isAddress(value: String): Boolean = value.startsWith("sip:", ignoreCase = true) ||
        value.startsWith("sips:", ignoreCase = true) || '@' in value

    @Suppress("DEPRECATION")
    fun syncTelecom(context: Context, settings: SipSettings, previous: SipSettings? = null) {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val enabled = settings.accounts.filter { it.enabled }
        val component = ComponentName(context, SipConnectionService::class.java)
        val knownHandles = previous?.accounts.orEmpty().map { handle(context, it.id) } +
            settings.accounts.map { handle(context, it.id) }
        val existing = if (context.checkSelfPermission(Manifest.permission.READ_PRIVILEGED_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED) {
            telecom.getPhoneAccountsForPackage().filter { it.componentName == component }
        } else knownHandles.distinct()
        val enabledIds = enabled.map { it.id }.toSet()
        existing.filter { it.id !in enabledIds }.forEach(telecom::unregisterPhoneAccount)
        enabled.forEach { account ->
            val handle = handle(context, account.id)
            val address = uri(account.address)
            val current = telecom.getPhoneAccount(handle)
            val old = previous?.accounts?.firstOrNull { it.id == account.id }
            val configChanged = old != null && old != account
            if (configChanged && current != null) {
                telecom.unregisterPhoneAccount(handle)
            }
            if (configChanged || current?.label?.toString() != account.name || current?.address != address) {
                telecom.registerPhoneAccount(PhoneAccount.builder(handle, account.name)
                    .setAddress(address)
                    .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
                    .setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_SIP, "sips"))
                    .build())
                if ((current == null || configChanged) &&
                    context.checkSelfPermission(Manifest.permission.MODIFY_PHONE_STATE) ==
                    PackageManager.PERMISSION_GRANTED) {
                    telecom.enablePhoneAccount(handle, true)
                }
            }
        }
        previous?.accounts.orEmpty().filter { old -> settings.accounts.none { it.id == old.id } }
            .forEach { telecom.unregisterPhoneAccount(handle(context, it.id)) }
    }

    private fun storage(context: Context) = AtomicFile(context.noBackupFilesDir.resolve("sip-accounts"))

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(KEY_ALIAS, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
    }
}
