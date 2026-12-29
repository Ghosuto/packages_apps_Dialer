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
 * limitations under the License
 */

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.android.dialer.expressive

import android.content.SharedPreferences
import android.os.Bundle
import android.provider.CallLog.Calls
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.android.dialer.R
import com.android.dialer.callbackreminder.CallbackReminderSheet
import com.android.dialer.callbackreminder.CallbackReminders
import com.android.incallui.answer.protocol.*
import com.android.incallui.call.CallList
import com.android.incallui.call.state.DialerCallState
import com.android.incallui.incall.protocol.PrimaryCallState

class ExpressiveAnswerFragment : ExpressiveCallFragment(), AnswerScreen {
    override val answering = true
    private lateinit var answerDelegate: AnswerScreenDelegate
    private var responses by mutableStateOf<List<String>>(emptyList())
    private var showResponses by mutableStateOf(false)
    private var showReminder by mutableStateOf(false)
    private var takingAction by mutableStateOf(false)
    private var answerScreenReady by mutableStateOf(false)
    private var incomingCallStyle by mutableStateOf(INCOMING_CALL_STYLE_DEFAULT)
    private lateinit var preferences: SharedPreferences
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == null || key == INCOMING_CALL_STYLE || key == SEPARATE_CALL_BUTTONS) {
            incomingCallStyle = readIncomingCallStyle(prefs)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        incomingCallStyle = readIncomingCallStyle(preferences)
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        answerDelegate = (requireActivity() as AnswerScreenDelegateFactory).newAnswerScreenDelegate(this)
        super.onViewCreated(view, savedInstanceState)
        answerScreenReady = true
        if (allowAnswerAndRelease()) answerDelegate.onAnswerAndReleaseButtonEnabled()
    }
    override fun onDestroyView() {
        answerScreenReady = false
        showResponses = false
        showReminder = false
        responses = emptyList()
        if (allowAnswerAndRelease()) answerDelegate.onAnswerAndReleaseButtonDisabled()
        answerDelegate.onAnswerScreenUnready()
        super.onDestroyView()
    }
    override fun onDestroy() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onDestroy()
    }
    private fun hasIncomingCall(): Boolean {
        if (!isIncomingState(primaryCallState.state())) return false
        val call = CallList.getInstance().getCallById(getCallId()) ?: return false
        return isIncomingState(call.state)
    }
    private fun canTakeAction() = answerScreenReady && !takingAction && !showResponses && !showReminder && hasIncomingCall()
    private fun answerCall() {
        if (!canTakeAction()) return
        takingAction = true
        answerDelegate.onAnswer(false)
    }
    private fun rejectCall() {
        if (!canTakeAction()) return
        takingAction = true
        answerDelegate.onReject()
    }
    private fun answerAndReleaseCall() {
        if (!canTakeAction() || !allowAnswerAndRelease()) return
        takingAction = true
        answerDelegate.onAnswerAndReleaseCall()
    }
    private fun answerAsVoicemail() {
        if (!canTakeAction()) return
        takingAction = true
        val call = CallList.getInstance().getCallById(getCallId())
        if (call != null) {
            com.android.dialer.localvoicemail.LocalVoicemailManager.getInstance()?.sendToVoicemail(call)
        }
    }
    private fun openResponses() {
        if (!canTakeAction() || responses.isEmpty()) return
        showResponses = true
    }
    private fun rejectWithResponse(response: String) {
        if (!answerScreenReady || takingAction || !showResponses || response !in responses || !hasIncomingCall()) return
        showResponses = false
        takingAction = true
        answerDelegate.onRejectCallWithMessage(response)
    }
    private fun canRemind() = primaryInfoState.numberPresentation() == Calls.PRESENTATION_ALLOWED &&
        CallbackReminders.canRemind(requireContext(), primaryInfoState.number())
    private fun openReminder() {
        if (!canTakeAction() || !canRemind()) return
        showReminder = true
    }
    private fun rejectWithReminder(time: Long) {
        if (!answerScreenReady || takingAction || !showReminder || !hasIncomingCall()) return
        showReminder = false
        takingAction = true
        val context = requireContext()
        CallbackReminders.showConfirmation(context, CallbackReminders.schedule(context,
            primaryInfoState.number().orEmpty(), primaryInfoState.name().orEmpty(), time))
        answerDelegate.onReject()
    }
    @Composable
    override fun CallGestureContainer(content: @Composable () -> Unit) {
        if (incomingCallStyle == INCOMING_CALL_STYLE_IOS) {
            content()
        } else if (incomingCallStyle == INCOMING_CALL_STYLE_GOOGLE) {
            IncomingCallGoogleSwipe(enabled = canTakeAction(),
                onAnswer = ::answerCall, onReject = ::rejectCall, content = content)
        } else {
            IncomingCallSwipe(enabled = canTakeAction(),
                onAnswer = ::answerCall, onReject = ::rejectCall, content = content)
        }
    }
    @Composable
    override fun AnswerActions(glassBackdrop: DialerGlassBackdrop?) {
        LaunchedEffect(takingAction) {
            if (takingAction) { kotlinx.coroutines.delay(5000); takingAction = false }
        }
        val actionsEnabled = canTakeAction()
        val voicemailEnabled = com.android.dialer.localvoicemail.LocalVoicemailManager.getInstance()
            ?.canSendToVoicemail(CallList.getInstance().getCallById(getCallId())) == true
        val callerStyle = rememberCallerScreenStyle()
        if (incomingCallStyle == INCOMING_CALL_STYLE_DEFAULT) IncomingCallHandle(
            enabled = actionsEnabled,
            callerStyle = callerStyle,
            glassBackdrop = glassBackdrop
        )
        if (incomingCallStyle == INCOMING_CALL_STYLE_GOOGLE) IncomingCallGoogleHandle(
            enabled = actionsEnabled,
            callerStyle = callerStyle,
            glassBackdrop = glassBackdrop
        )
        if (primaryInfoState.answeringDisconnectsOngoingCall()) Text(stringResource(R.string.expressive_answer_ends_call), Modifier.padding(12.dp))
        if (allowAnswerAndRelease()) TextButton(onClick = ::answerAndReleaseCall, enabled = actionsEnabled) {
            Text(stringResource(R.string.expressive_answer_release))
        }
        val showReply = responses.isNotEmpty()
        val showVoicemail = voicemailEnabled && incomingCallStyle != INCOMING_CALL_STYLE_IOS
        val showRemind = remember(primaryInfoState) { canRemind() }
        if (showReply || showVoicemail || showRemind) {
            AnswerActionRow(showReply, showVoicemail, showRemind, actionsEnabled, callerStyle, glassBackdrop)
        }
        if (incomingCallStyle == INCOMING_CALL_STYLE_IOS) IncomingCallButtons(
            enabled = actionsEnabled, onAnswer = ::answerCall, onReject = ::rejectCall,
            onVoicemail = if (voicemailEnabled) (::answerAsVoicemail) else null,
            callerStyle = callerStyle,
            modifier = Modifier.padding(top = 28.dp, bottom = 24.dp))
        if (primaryInfoState.isSpam() || primaryInfoState.carrierSpamStatus() == com.android.dialer.spam.CarrierCallIdentity.SPAM_CONFIRMED ||
                primaryInfoState.carrierSpamStatus() == com.android.dialer.spam.CarrierCallIdentity.SPAM_SUSPECTED) {
            CarrierSpamActionButtons(primaryInfoState.number().orEmpty())
        }
        if (takingAction) Text(stringResource(R.string.expressive_connecting), Modifier.padding(8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite })
        if (showReminder) CallbackReminderSheet(
            primaryInfoState.name()?.takeIf { it.isNotBlank() } ?: primaryInfoState.number().orEmpty(),
            pending = null, declinesCall = true, onPick = ::rejectWithReminder,
            onCancelReminder = {}, onDismiss = { showReminder = false })
        if (showResponses) DialerModalBottomSheet(onDismissRequest = { showResponses = false }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                Text(
                    stringResource(R.string.expressive_reply),
                    Modifier.padding(bottom = 16.dp),
                    style = MaterialTheme.typography.headlineSmallEmphasized
                )
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val canReply = answerScreenReady && !takingAction && hasIncomingCall()
                    responses.forEachIndexed { index, response ->
                        Surface(
                            onClick = { rejectWithResponse(response) },
                            enabled = canReply,
                            shape = dialerGroupedShape(index == 0, index == responses.lastIndex),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Symbol(DialerSymbol.Message, modifier = Modifier.size(20.dp))
                                Text(response, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
    @Composable
    private fun AnswerActionRow(
        showReply: Boolean, showVoicemail: Boolean, showRemind: Boolean, enabled: Boolean,
        callerStyle: String, glassBackdrop: DialerGlassBackdrop? = null
    ) {
        val useLiveGlass = glassBackdrop != null && (
            callerStyle == CALLER_STYLE_COLOROS17 ||
            callerStyle == CALLER_STYLE_ONEUI9 ||
            callerStyle == CALLER_STYLE_NOS_REDESIGN
        )
        val containerColor = when {
            useLiveGlass -> Color.Transparent
            callerStyle == CALLER_STYLE_NOS_REDESIGN -> Color(0xFF242424).copy(alpha = 0.85f)
            callerStyle == CALLER_STYLE_COLOROS17 -> Color.White.copy(alpha = 0.16f)
            callerStyle == CALLER_STYLE_ONEUI9 -> Color.White.copy(alpha = 0.18f)
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        }
        val glassTint = when (callerStyle) {
            CALLER_STYLE_NOS_REDESIGN -> Color(0xFF1E1E1E).copy(alpha = 0.62f)
            CALLER_STYLE_COLOROS17 -> Color.White.copy(alpha = 0.14f)
            CALLER_STYLE_ONEUI9 -> Color.White.copy(alpha = 0.16f)
            else -> Color.White.copy(alpha = 0.14f)
        }
        val contentColor = when (callerStyle) {
            CALLER_STYLE_NOS_REDESIGN, CALLER_STYLE_COLOROS17, CALLER_STYLE_ONEUI9 -> Color.White
            else -> MaterialTheme.colorScheme.onSurface
        }
        val border = when (callerStyle) {
            CALLER_STYLE_NOS_REDESIGN -> BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
            CALLER_STYLE_COLOROS17 -> BorderStroke(1.1.dp, Color.White.copy(alpha = 0.30f))
            CALLER_STYLE_ONEUI9 -> BorderStroke(1.dp, Color.White.copy(alpha = 0.24f))
            else -> null
        }
        val pillGlassModifier = if (useLiveGlass && glassBackdrop != null) {
            Modifier
                .dialerGlass(
                    backdrop = glassBackdrop,
                    shape = CircleShape,
                    blurRadius = 22.dp,
                    tint = glassTint,
                    highlight = Color.White.copy(alpha = 0.28f)
                )
                .clip(CircleShape)
        } else {
            Modifier
        }
        val buttonColors = ButtonDefaults.filledTonalButtonColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
        val reply = stringResource(R.string.expressive_reply)
        val shortReply = stringResource(R.string.callback_reminder_short_reply)
        val voicemail = stringResource(R.string.expressive_voicemail)
        val remind = stringResource(R.string.callback_reminder_remind_me)
        val textMeasurer = rememberTextMeasurer()
        val textStyle = MaterialTheme.typography.labelLarge
        BoxWithConstraints(Modifier.padding(top = 8.dp)) {
            val density = LocalDensity.current
            val (compactReply, compactRemind) = remember(maxWidth, density, textStyle, showReply, showVoicemail,
                showRemind, reply, voicemail, remind) {
                fun buttonWidth(label: String) = with(density) {
                    textMeasurer.measure(label, textStyle, maxLines = 1).size.width.toDp()
                } + 60.dp
                fun fits(remindWidth: Dp): Boolean {
                    val widths = listOfNotNull(
                        if (showReply) buttonWidth(reply) else null,
                        if (showVoicemail) buttonWidth(voicemail) else null,
                        remindWidth
                    )
                    return widths.fold(10.dp * (widths.size - 1)) { total, width -> total + width } <= maxWidth
                }
                when {
                    !showRemind || fits(buttonWidth(remind)) -> false to false
                    fits(48.dp) -> false to true
                    else -> true to true
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showReply) AnswerActionButton(DialerSymbol.Message, if (compactReply) shortReply else reply,
                    enabled, ::openResponses, buttonColors, border, pillGlassModifier)
                if (showVoicemail) AnswerActionButton(DialerSymbol.Voicemail, voicemail, enabled, ::answerAsVoicemail,
                    buttonColors, border,
                    (if (showRemind) Modifier.weight(1f, fill = false) else Modifier).then(pillGlassModifier))
                if (showRemind && compactRemind) FilledTonalIconButton(
                    onClick = ::openReminder,
                    enabled = enabled,
                    modifier = Modifier.size(48.dp).then(pillGlassModifier),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = containerColor,
                        contentColor = contentColor
                    )
                ) { Symbol(DialerSymbol.Bell, remind, Modifier.size(18.dp)) }
                else if (showRemind) AnswerActionButton(DialerSymbol.Bell, remind, enabled, ::openReminder,
                    buttonColors, border, pillGlassModifier)
            }
        }
    }
    @Composable
    private fun AnswerActionButton(
        symbol: DialerSymbol, label: String, enabled: Boolean, onClick: () -> Unit,
        colors: ButtonColors, border: BorderStroke?, modifier: Modifier = Modifier
    ) {
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.height(48.dp),
            shape = CircleShape,
            colors = colors,
            border = border,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
        ) {
            Symbol(symbol, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    override fun getCallId(): String = requireArguments().getString("call_id")!!
    override fun isRttCall() = false
    override fun isVideoCall() = false
    override fun isVideoUpgradeRequest() = false
    override fun allowAnswerAndRelease() = requireArguments().getBoolean("release")
    override fun isActionTimeout() = ::answerDelegate.isInitialized && answerDelegate.isActionTimeout
    override fun setTextResponses(textResponses: List<String>) {
        responses = textResponses.toList()
        if (responses.isEmpty()) showResponses = false
    }
    override fun setCallState(primaryCallState: PrimaryCallState) {
        super.setCallState(primaryCallState)
        if (!hasIncomingCall()) {
            showResponses = false
            showReminder = false
        }
    }
    override fun hasPendingDialogs() = showResponses || showReminder
    override fun dismissPendingDialogs() {
        showResponses = false
        showReminder = false
    }
    override fun getAnswerScreenFragment(): Fragment = this
    companion object {
        private const val INCOMING_CALL_STYLE = "incoming_call_style"
        private const val SEPARATE_CALL_BUTTONS = "separate_call_buttons"
        private const val INCOMING_CALL_STYLE_DEFAULT = "default"
        private const val INCOMING_CALL_STYLE_IOS = "ios"
        private const val INCOMING_CALL_STYLE_GOOGLE = "google"
        private fun isIncomingState(state: Int) = state == DialerCallState.INCOMING || state == DialerCallState.CALL_WAITING
        private fun readIncomingCallStyle(prefs: SharedPreferences): String {
            return prefs.getString(INCOMING_CALL_STYLE, null)
                ?: if (prefs.getBoolean(SEPARATE_CALL_BUTTONS, false)) INCOMING_CALL_STYLE_IOS
                else INCOMING_CALL_STYLE_DEFAULT
        }
        @JvmStatic fun create(callId: String, release: Boolean) = ExpressiveAnswerFragment().apply {
            arguments = Bundle().apply { putString("call_id", callId); putBoolean("release", release) }
        }
    }
}
