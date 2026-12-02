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
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.linphone.core.Account
import org.linphone.core.Address
import org.linphone.core.AuthInfo
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.Reason
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType
import java.util.UUID

internal object SipEngine {
    private data class Registration(val config: SipAccount, val account: Account, val auth: AuthInfo)
    private data class Outgoing(val accountId: String, val target: String, val connection: SipConnection)

    private val handler = Handler(Looper.getMainLooper())
    private val registrations = mutableMapOf<String, Registration>()
    private val calls = mutableMapOf<Long, SipConnection>()
    private val incoming = mutableMapOf<String, Call>()
    private val outgoing = mutableSetOf<Outgoing>()
    private val mutableStatus = MutableStateFlow<Map<String, RegistrationState>>(emptyMap())
    val status = mutableStatus.asStateFlow()

    private lateinit var context: Context
    private var core: Core? = null
    private var settings = SipSettings()
    private var receiving = false

    private val listener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(
            core: Core, account: Account, state: RegistrationState, message: String
        ) {
            val id = account.params.idkey ?: return
            val registration = registrations[id] ?: return
            if (registration.account.nativePointer != account.nativePointer) return
            mutableStatus.value = mutableStatus.value + (id to state)
            if (state == RegistrationState.Failed) {
                Log.w(TAG, "SIP registration failed over ${registration.config.transport} " +
                    "on port ${registration.config.port}: reason=${account.error}, " +
                    "code=${account.errorInfo?.protocolCode}")
            }
            if (state == RegistrationState.Ok) handler.post {
                if (registrations[id]?.account?.nativePointer == account.nativePointer &&
                    account.state == RegistrationState.Ok) {
                    outgoing.filter { it.accountId == id }.forEach(::invite)
                }
            }
        }

        override fun onCallStateChanged(core: Core, call: Call, state: Call.State, message: String) {
            if (state == Call.State.IncomingReceived) {
                handler.post {
                    if (call.state == Call.State.IncomingReceived || call.state == Call.State.IncomingEarlyMedia) {
                        reportIncoming(call)
                    }
                }
                return
            }
            calls[call.nativePointer]?.let { connection ->
                connection.update(state, call.reason)
                when (state) {
                    Call.State.StreamsRunning -> {
                        call.currentParams.usedAudioPayloadType?.let { codec ->
                            Log.i(TAG, "SIP audio codec: ${codec.mimeType}/${codec.clockRate}, " +
                                "input=${call.inputAudioDevice?.type}, output=${call.outputAudioDevice?.type}")
                        }
                    }
                    Call.State.End, Call.State.Error -> {
                        call.audioStats?.let { stats ->
                            Log.i(TAG, "SIP audio stats: localLoss=${stats.localLossRate}%, " +
                                "remoteLoss=${stats.receiverLossRate}%, late=${stats.localLateRate}%, " +
                                "jitterBuffer=${stats.jitterBufferSizeMs} ms")
                        }
                    }
                    else -> Unit
                }
            }
            if (state == Call.State.Released) {
                calls.remove(call.nativePointer)
                incoming.values.removeAll { it.nativePointer == call.nativePointer }
                handler.post(::reconcile)
            }
        }
    }

    fun configure(context: Context, settings: SipSettings, receive: Boolean) {
        this.context = context.applicationContext
        this.settings = settings
        receiving = receive && settings.receiveCalls
        reconcile()
    }

    fun dial(context: Context, config: SipSettings, id: String, target: String, connection: SipConnection) {
        this.context = context.applicationContext
        settings = config
        val account = settings.accounts.firstOrNull { it.enabled && it.id == id }
        if (account == null) {
            connection.fail()
            return
        }
        val request = Outgoing(id, target, connection)
        outgoing += request
        connection.cancelPending = {
            outgoing.remove(request)
            reconcile()
        }
        reconcile()
        val registration = registrations[id]
        when {
            registration == null || registration.config != account -> fail(request)
            registration.account.state == RegistrationState.Ok ||
                registration.account.state == RegistrationState.Refreshing -> invite(request)
            else -> handler.postDelayed({ if (request in outgoing) fail(request) }, 12_000)
        }
    }

    fun takeIncoming(token: String, connection: SipConnection): Call? {
        val call = incoming.remove(token) ?: return null
        if (call.state != Call.State.IncomingReceived && call.state != Call.State.IncomingEarlyMedia) {
            return null
        }
        calls[call.nativePointer] = connection
        return call
    }

    fun rejectIncoming(token: String) {
        incoming.remove(token)?.decline(Reason.Busy)
    }

    private fun invite(request: Outgoing) {
        if (!outgoing.remove(request)) return
        request.connection.cancelPending = null
        val registration = registrations[request.accountId]
        val active = core
        val call = if (active != null && registration != null) runCatching {
            val target = address(request.target) ?: return@runCatching null
            val params = active.createCallParams(null) ?: return@runCatching null
            params.account = registration.account
            params.isVideoEnabled = false
            active.inviteAddressWithParams(target, params)
        }.getOrNull() else null
        if (call == null) {
            request.connection.fail()
            reconcile()
            return
        }
        calls[call.nativePointer] = request.connection
        request.connection.attach(call)
        request.connection.update(call.state, call.reason)
    }

    private fun fail(request: Outgoing) {
        outgoing.remove(request)
        request.connection.cancelPending = null
        request.connection.fail()
        reconcile()
    }

    private fun reportIncoming(call: Call) {
        val id = call.params?.account?.params?.idkey
            ?: call.toAddress?.let { to ->
                registrations.values.singleOrNull {
                    it.account.params.identityAddress?.weakEqual(to) == true
                }?.config?.id
            }
        if (!receiving || id == null || settings.accounts.none { it.enabled && it.id == id } ||
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            call.decline(Reason.Declined)
            return
        }
        val telecom = context.getSystemService(TelecomManager::class.java)
        val handle = SipAccounts.handle(context, id)
        val remote = call.remoteAddress ?: run {
            call.decline(Reason.Declined)
            return
        }
        try {
            if (telecom.getPhoneAccount(handle)?.isEnabled != true) {
                call.decline(Reason.Busy)
                return
            }
            val token = UUID.randomUUID().toString()
            incoming[token] = call
            val uri = SipAccounts.uri(remote.asStringUriOnly())
            telecom.addNewIncomingCall(handle, Bundle().apply {
                putString(SipConnectionService.EXTRA_TOKEN, token)
                putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, uri)
            })
            handler.postDelayed({ rejectIncoming(token) }, 10_000)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not report SIP call to Telecom", error)
            incoming.values.removeAll { it.nativePointer == call.nativePointer }
            call.decline(Reason.Busy)
        }
    }

    private fun reconcile() {
        val needed = settings.accounts.filter { config ->
            config.enabled && (receiving || outgoing.any { it.accountId == config.id })
        }
        if (needed.isEmpty() && calls.isEmpty() && incoming.isEmpty()) {
            core?.let {
                core = null
                it.removeListener(listener)
                it.stop()
            }
            registrations.clear()
            mutableStatus.value = emptyMap()
            return
        }
        if (needed.isEmpty()) return
        val active = core ?: runCatching {
            val factory = Factory.instance()
            val config = factory.createConfigFromString(
                "[audio]\nandroid_disable_audio_focus_requests=1\n"
            )
            factory.createCoreWithConfig(config, context).also {
                it.addListener(listener)
                it.isAutoIterateEnabled = true
                it.isPushNotificationEnabled = false
                it.isVideoCaptureEnabled = false
                it.isVideoDisplayEnabled = false
                it.isNativeRingingEnabled = false
                it.disableCallRinging(true)
                it.ringback = null
                check(it.start() == 0)
                preferWidebandAudio(it)
                core = it
            }
        }.onFailure { Log.e(TAG, "Could not start SIP engine", it) }.getOrNull()
        if (active == null) {
            mutableStatus.value = needed.associate { it.id to RegistrationState.Failed }
            return
        }
        if (calls.isEmpty() && incoming.isEmpty()) {
            val removed = registrations.filterValues { old -> needed.none { it == old.config } }
            for ((id, old) in removed) {
                registrations.remove(id)
                active.removeAccount(old.account)
                active.removeAuthInfo(old.auth)
                mutableStatus.value = mutableStatus.value - id
            }
        }
        needed.filter { config -> registrations[config.id] == null ||
            (calls.isEmpty() && incoming.isEmpty() && registrations[config.id]?.config != config) }
            .forEach { addAccount(active, it) }
    }

    private fun preferWidebandAudio(core: Core) {
        val codecs = core.audioPayloadTypes
        val preferred = listOf("opus", "G722").flatMap { name ->
            codecs.filter { it.mimeType.equals(name, ignoreCase = true) }
        }
        preferred.forEach { codec ->
            if (!codec.enabled() && codec.enable(true) != 0) {
                Log.w(TAG, "Could not enable SIP audio codec ${codec.mimeType}")
            }
        }
        core.audioPayloadTypes = (preferred + codecs.filterNot { it in preferred }).toTypedArray()
    }

    private fun addAccount(active: Core, config: SipAccount) {
        val state = runCatching {
            val factory = Factory.instance()
            val identity = requireNotNull(address(config.address))
            val server = requireNotNull(address("${config.host}:${config.port}"))
            server.transport = when (config.transport) {
                SipTransport.TLS -> TransportType.Tls
                SipTransport.TCP -> TransportType.Tcp
                SipTransport.UDP -> TransportType.Udp
            }
            val route = if (config.proxy.isBlank()) server else requireNotNull(address(config.proxy)).apply {
                transport = server.transport
            }
            val params = active.createAccountParams().apply {
                identityAddress = identity
                serverAddress = server
                isRegisterEnabled = true
                idkey = config.id
                check(setRoutesAddresses(arrayOf(route)) == 0)
            }
            val auth = factory.createAuthInfo(config.username, null, config.password, null, null, config.host)
            val account = active.createAccount(params)
            active.addAuthInfo(auth)
            registrations[config.id] = Registration(config, account, auth)
            if (active.addAccount(account) != 0) {
                registrations.remove(config.id)
                active.removeAuthInfo(auth)
                RegistrationState.Failed
            } else account.state
        }.getOrElse { RegistrationState.Failed }
        mutableStatus.value = mutableStatus.value + (config.id to state)
    }

    private fun address(target: String): Address? {
        val uri = when {
            target.startsWith("sips:", true) -> "sips:" + target.substring(5)
            target.startsWith("sip:", true) -> "sip:" + target.substring(4)
            else -> "sip:$target"
        }
        return Factory.instance().createAddress(uri)
    }

    private const val TAG = "DialerSip"
}
