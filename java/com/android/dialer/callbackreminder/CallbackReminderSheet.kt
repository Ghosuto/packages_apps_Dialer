/*
 * Copyright (C) 2026 Lunaris AOSP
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
package com.android.dialer.callbackreminder

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.android.dialer.R
import com.android.dialer.expressive.DialerModalBottomSheet
import com.android.dialer.expressive.DialerSymbol
import com.android.dialer.expressive.Symbol
import com.android.dialer.expressive.dialerGroupedShape
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

private const val CUSTOM_DAYS = 7

@Composable
internal fun CallbackReminderSheet(
    name: String, pending: CallbackReminder?, declinesCall: Boolean = false,
    onPick: (Long) -> Unit, onCancelReminder: () -> Unit, onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var custom by rememberSaveable { mutableStateOf(false) }
    DialerModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(stringResource(R.string.callback_reminder_call_back, name),
                style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(when {
                declinesCall -> stringResource(R.string.callback_reminder_declines_call)
                pending != null -> stringResource(R.string.callback_reminder_set,
                    CallbackReminders.formatTime(context, pending.time))
                else -> stringResource(R.string.callback_reminder_choose_time)
            }, Modifier.padding(top = 4.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (custom) CustomTime(declinesCall, onPick, onBack = { custom = false })
            else {
                val opened = remember { ZonedDateTime.now() }
                val presets = remember { CallbackReminderPreset.availableAt(opened) }
                val canCancel = pending != null && !declinesCall
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    presets.forEachIndexed { index, preset ->
                        ReminderRow(DialerSymbol.Bell, stringResource(preset.label), first = index == 0, last = false,
                            detail = if (preset.isTimeOfDay) DateUtils.formatDateTime(context,
                                preset.timeFrom(opened).toInstant().toEpochMilli(), DateUtils.FORMAT_SHOW_TIME) else null,
                            onClick = { onPick(preset.timeFrom(ZonedDateTime.now()).toInstant().toEpochMilli()) })
                    }
                    ReminderRow(DialerSymbol.Edit, stringResource(R.string.callback_reminder_custom),
                        first = false, last = !canCancel, onClick = { custom = true })
                    if (canCancel) ReminderRow(DialerSymbol.Delete, stringResource(R.string.callback_reminder_cancel),
                        first = false, last = true, destructive = true, onClick = onCancelReminder)
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(
    icon: DialerSymbol, label: String, first: Boolean, last: Boolean, destructive: Boolean = false,
    detail: String? = null, onClick: () -> Unit
) {
    Surface(onClick = onClick, shape = dialerGroupedShape(first, last),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Symbol(icon, modifier = Modifier.size(20.dp))
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CustomTime(declinesCall: Boolean, onPick: (Long) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val opened = remember { ZonedDateTime.now() }
    val suggested = remember { suggestedCustomTime(opened) }
    val today = opened.truncatedTo(ChronoUnit.DAYS)
    var day by rememberSaveable {
        mutableIntStateOf(ChronoUnit.DAYS.between(opened.toLocalDate(), suggested.toLocalDate()).toInt())
    }
    val time = rememberTimePickerState(suggested.hour, suggested.minute, DateFormat.is24HourFormat(context))
    val selected = today.plusDays(day.toLong()).withHour(time.hour).withMinute(time.minute)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(CUSTOM_DAYS) { index ->
                FilterChip(selected = day == index, onClick = { day = index }, label = {
                    Text(when (index) {
                        0 -> stringResource(R.string.callback_reminder_today)
                        1 -> stringResource(R.string.callback_reminder_tomorrow)
                        else -> DateUtils.formatDateTime(context, today.plusDays(index.toLong()).toInstant().toEpochMilli(),
                            DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or
                                DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_ALL)
                    })
                })
            }
        }
        TimePicker(time)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.expressive_back)) }
            Button(
                onClick = { if (selected.isAfter(ZonedDateTime.now())) onPick(selected.toInstant().toEpochMilli()) },
                enabled = selected.isAfter(ZonedDateTime.now())
            ) {
                Text(stringResource(if (declinesCall) R.string.callback_reminder_decline_and_set
                    else R.string.callback_reminder_confirm))
            }
        }
    }
}
