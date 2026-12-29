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
import android.os.Handler
import android.os.Looper
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.android.dialer.R
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.Reason

class SipConnectionService : ConnectionService() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        val address = request.address
        val target = address?.schemeSpecificPart?.takeIf { it.isNotBlank() }?.let { destination ->
            when (address.scheme) {
                PhoneAccount.SCHEME_SIP -> "sip:$destination"
                "sips" -> "sips:$destination"
                else -> null
            }
        }
        val id = request.accountHandle?.id
        if (id == null || target.isNullOrBlank() ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        }
        val connection = SipConnection(this).apply {
            setAddress(request.address, TelecomManager.PRESENTATION_ALLOWED)
            setDialing()
        }
        val begin = Runnable {
            connection.cancelPending = null
            val settings = runCatching { SipAccounts.load(this) }.getOrNull()
            if (settings == null) connection.fail()
            else SipEngine.dial(this, settings, id, target, connection)
        }
        connection.cancelPending = { handler.removeCallbacks(begin) }
        handler.post(begin)
        return connection
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ): Connection {
        val token = request.extras?.getString(EXTRA_TOKEN)
            ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))
        val connection = SipConnection(this)
        val call = SipEngine.takeIncoming(token, connection)
            ?: return Connection.createFailedConnection(DisconnectCause(DisconnectCause.CANCELED))
        connection.attach(call)
        call.remoteAddress?.let { address ->
            connection.setAddress(SipAccounts.uri(address.asStringUriOnly()),
                TelecomManager.PRESENTATION_ALLOWED)
            address.displayName?.takeIf { it.isNotBlank() }?.let {
                connection.setCallerDisplayName(it, TelecomManager.PRESENTATION_ALLOWED)
            }
        }
        connection.setRinging()
        return connection
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest
    ) {
        request.extras?.getString(EXTRA_TOKEN)?.let(SipEngine::rejectIncoming)
    }

    companion object {
        internal const val EXTRA_TOKEN = "com.android.dialer.sip.INCOMING_TOKEN"
    }
}

internal class SipConnection(private val context: Context) : Connection() {
    private var call: Call? = null
    private var disconnectCode: Int? = null
    private var muted = false
    private var audioRoute = emptyList<AudioDevice.Type>()
    var cancelPending: (() -> Unit)? = null

    init {
        setAudioModeIsVoip(true)
    }

    fun attach(call: Call) {
        this.call = call
        call.microphoneMuted = muted
    }

    fun update(state: Call.State, reason: Reason) {
        if (this.state == STATE_DISCONNECTED) return
        setRingbackRequested(state == Call.State.OutgoingRinging)
        when (state) {
            Call.State.Connected, Call.State.StreamsRunning -> {
                connectionCapabilities = CAPABILITY_SUPPORT_HOLD or CAPABILITY_HOLD or CAPABILITY_MUTE
                setActive()
                applyAudioRoute()
            }
            Call.State.Paused -> setOnHold()
            Call.State.End, Call.State.Error, Call.State.Released -> finish(disconnectCode ?: when (reason) {
                Reason.Busy -> DisconnectCause.BUSY
                Reason.Declined -> DisconnectCause.REJECTED
                else -> when {
                    this.state == STATE_RINGING -> DisconnectCause.MISSED
                    state == Call.State.Error -> DisconnectCause.ERROR
                    else -> DisconnectCause.REMOTE
                }
            })
            else -> Unit
        }
    }

    override fun onAnswer() {
        val sdkCall = call ?: return
        val params = sdkCall.core.createCallParams(sdkCall)?.apply { isVideoEnabled = false }
        if (params == null || sdkCall.acceptWithParams(params) != 0) {
            sdkCall.terminate()
            fail()
        }
    }

    override fun onAnswer(videoState: Int) = onAnswer()

    override fun onReject() {
        disconnectCode = DisconnectCause.REJECTED
        call?.decline(Reason.Declined)
        finish(DisconnectCause.REJECTED)
    }

    override fun onAbort() = disconnect(DisconnectCause.CANCELED)

    override fun onDisconnect() = disconnect(DisconnectCause.LOCAL)

    override fun onHold() {
        call?.pause()
    }

    override fun onUnhold() {
        call?.resume()
    }

    override fun onPlayDtmfTone(c: Char) {
        call?.sendDtmf(c)
    }

    @Deprecated("Telecom reports mute state through CallAudioState on older Android versions")
    override fun onCallAudioStateChanged(state: CallAudioState) {
        setMuted(state.isMuted)
        updateAudioEndpoint(when (state.route) {
            CallAudioState.ROUTE_SPEAKER -> CallEndpoint.TYPE_SPEAKER
            CallAudioState.ROUTE_WIRED_HEADSET -> CallEndpoint.TYPE_WIRED_HEADSET
            CallAudioState.ROUTE_BLUETOOTH -> CallEndpoint.TYPE_BLUETOOTH
            CallAudioState.ROUTE_EARPIECE -> CallEndpoint.TYPE_EARPIECE
            else -> CallEndpoint.TYPE_UNKNOWN
        })
    }

    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) = updateAudioEndpoint(callEndpoint.endpointType)

    override fun onMuteStateChanged(isMuted: Boolean) = setMuted(isMuted)

    fun fail() = finish(DisconnectCause.ERROR)

    private fun setMuted(isMuted: Boolean) {
        muted = isMuted
        call?.microphoneMuted = isMuted
    }

    private fun updateAudioEndpoint(endpoint: Int) {
        audioRoute = when (endpoint) {
            CallEndpoint.TYPE_SPEAKER -> listOf(AudioDevice.Type.Speaker)
            CallEndpoint.TYPE_EARPIECE -> listOf(AudioDevice.Type.Earpiece)
            CallEndpoint.TYPE_WIRED_HEADSET -> listOf(
                AudioDevice.Type.Headset, AudioDevice.Type.Headphones, AudioDevice.Type.GenericUsb
            )
            CallEndpoint.TYPE_BLUETOOTH -> listOf(
                AudioDevice.Type.Bluetooth, AudioDevice.Type.HearingAid, AudioDevice.Type.BluetoothA2DP
            )
            else -> emptyList()
        }
        applyAudioRoute()
    }

    private fun applyAudioRoute() {
        val sdkCall = call ?: return
        if (audioRoute.isEmpty() || state != STATE_ACTIVE) return
        val devices = sdkCall.core.extendedAudioDevices
        val output = audioRoute.firstNotNullOfOrNull { type ->
            devices.firstOrNull { it.type == type && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay) }
        }
        if (output != null && sdkCall.outputAudioDevice?.id != output.id) {
            sdkCall.outputAudioDevice = output
        }
        val input = audioRoute.firstNotNullOfOrNull { type ->
            devices.firstOrNull { it.type == type && it.hasCapability(AudioDevice.Capabilities.CapabilityRecord) }
        } ?: devices.firstOrNull { it.type == AudioDevice.Type.Microphone }
        if (input != null && sdkCall.inputAudioDevice?.id != input.id) {
            sdkCall.inputAudioDevice = input
        }
    }

    private fun disconnect(code: Int) {
        disconnectCode = code
        cancelPending?.invoke()
        call?.terminate()
        finish(code)
    }

    private fun finish(code: Int) {
        if (state == STATE_DISCONNECTED) return
        cancelPending = null
        call = null
        setRingbackRequested(false)
        setDisconnected(if (code == DisconnectCause.ERROR) {
            val message = context.getText(R.string.sip_call_failed)
            DisconnectCause(code, message, message, null)
        } else DisconnectCause(code))
        destroy()
    }
}
