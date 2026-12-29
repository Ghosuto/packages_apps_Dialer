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

import android.bluetooth.BluetoothDevice
import android.telecom.CallAudioState
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.dialer.R
import com.android.incallui.util.BluetoothUtil

internal data class AudioRouteButtonDisplay(
    val symbol: DialerSymbol,
    @StringRes val labelRes: Int,
    val selected: Boolean
)

internal fun hasMultipleAudioRoutes(state: CallAudioState?): Boolean {
    if (state == null) return false
    val mask = state.supportedRouteMask
    if (mask and CallAudioState.ROUTE_BLUETOOTH != 0) return true
    val supportedCount = listOf(
        CallAudioState.ROUTE_EARPIECE,
        CallAudioState.ROUTE_WIRED_HEADSET,
        CallAudioState.ROUTE_SPEAKER
    ).count { mask and it != 0 }
    return supportedCount > 2
}

internal fun audioRouteButtonDisplay(
    state: CallAudioState?,
    preferSpeakerWhenIdle: Boolean = false
): AudioRouteButtonDisplay = when (state?.route) {
    CallAudioState.ROUTE_BLUETOOTH ->
        AudioRouteButtonDisplay(DialerSymbol.Bluetooth, R.string.expressive_bluetooth, selected = true)
    CallAudioState.ROUTE_WIRED_HEADSET ->
        AudioRouteButtonDisplay(DialerSymbol.Headset, R.string.expressive_headset, selected = false)
    CallAudioState.ROUTE_SPEAKER ->
        AudioRouteButtonDisplay(DialerSymbol.Speaker, R.string.expressive_speaker, selected = true)
    else -> if (preferSpeakerWhenIdle && !hasMultipleAudioRoutes(state)) {
        AudioRouteButtonDisplay(DialerSymbol.Speaker, R.string.expressive_speaker, selected = false)
    } else {
        AudioRouteButtonDisplay(DialerSymbol.Phone, R.string.expressive_audio, selected = false)
    }
}

private data class AudioRouteOption(
    val route: Int,
    val icon: DialerSymbol,
    val label: String,
    val selected: Boolean,
    val bluetoothDevice: BluetoothDevice? = null
)

@Composable
internal fun AudioRouteSheet(
    state: CallAudioState,
    onDismiss: () -> Unit,
    onSelect: (Int, BluetoothDevice?) -> Unit
) {
    val earpieceLabel = stringResource(R.string.expressive_earpiece)
    val headsetLabel = stringResource(R.string.expressive_headset)
    val bluetoothFallbackLabel = stringResource(R.string.expressive_bluetooth)
    val speakerLabel = stringResource(R.string.expressive_speaker)

    val routes = buildList {
        if (state.supportedRouteMask and CallAudioState.ROUTE_BLUETOOTH != 0) {
            val bluetoothDevices = state.supportedBluetoothDevices.orEmpty()
            if (bluetoothDevices.isNotEmpty()) {
                val activeDevice = state.activeBluetoothDevice
                bluetoothDevices.forEach { device ->
                    val alias = BluetoothUtil.getAliasName(device).orEmpty().ifBlank { bluetoothFallbackLabel }
                    val selected = state.route == CallAudioState.ROUTE_BLUETOOTH &&
                        (bluetoothDevices.size == 1 || device == activeDevice)
                    add(AudioRouteOption(CallAudioState.ROUTE_BLUETOOTH, DialerSymbol.Bluetooth, alias, selected, device))
                }
            } else {
                add(AudioRouteOption(
                    CallAudioState.ROUTE_BLUETOOTH,
                    DialerSymbol.Bluetooth,
                    bluetoothFallbackLabel,
                    state.route == CallAudioState.ROUTE_BLUETOOTH
                ))
            }
        }
        if (state.supportedRouteMask and CallAudioState.ROUTE_EARPIECE != 0) {
            add(AudioRouteOption(
                CallAudioState.ROUTE_EARPIECE,
                DialerSymbol.Phone,
                earpieceLabel,
                state.route == CallAudioState.ROUTE_EARPIECE
            ))
        }
        if (state.supportedRouteMask and CallAudioState.ROUTE_WIRED_HEADSET != 0) {
            add(AudioRouteOption(
                CallAudioState.ROUTE_WIRED_HEADSET,
                DialerSymbol.Headset,
                headsetLabel,
                state.route == CallAudioState.ROUTE_WIRED_HEADSET
            ))
        }
        if (state.supportedRouteMask and CallAudioState.ROUTE_SPEAKER != 0) {
            add(AudioRouteOption(
                CallAudioState.ROUTE_SPEAKER,
                DialerSymbol.Speaker,
                speakerLabel,
                state.route == CallAudioState.ROUTE_SPEAKER
            ))
        }
    }
    val haptic = LocalHapticFeedback.current
    DialerModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.expressive_choose_audio), Modifier.padding(bottom = 16.dp),
                style = MaterialTheme.typography.headlineSmallEmphasized)
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                routes.forEachIndexed { index, option ->
                    val isSelected = option.selected
                    val container by animateColorAsState(
                        if (isSelected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        MaterialTheme.motionScheme.fastEffectsSpec(), label = "audio bg"
                    )
                    val content by animateColorAsState(
                        if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface,
                        MaterialTheme.motionScheme.fastEffectsSpec(), label = "audio fg"
                    )
                    val interaction = remember { MutableInteractionSource() }
                    Surface(
                        shape = dialerGroupedShape(index == 0, index == routes.lastIndex),
                        color = container,
                        contentColor = content
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .selectable(
                                    selected = isSelected,
                                    interactionSource = interaction,
                                    indication = LocalIndication.current,
                                    role = Role.RadioButton,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelect(option.route, option.bluetoothDevice)
                                    }
                                )
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Symbol(option.icon)
                            Text(
                                option.label,
                                Modifier.weight(1f).padding(horizontal = 16.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = if (isSelected) MaterialTheme.typography.titleMediumEmphasized
                                else MaterialTheme.typography.titleMedium
                            )
                            if (isSelected) Symbol(DialerSymbol.Check, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}
