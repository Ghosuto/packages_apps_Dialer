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
 * limitations under the License
 */

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)
package com.android.dialer.expressive

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.preference.PreferenceManager
import com.android.dialer.R
import kotlinx.coroutines.CancellationException

internal const val PREF_POST_CALL_SUMMARY = "post_call_summary_sheet"

data class PostCallEvent(
    val number: String,
    val durationSeconds: Long,
    val disconnectTimeMillis: Long,
    val isIncoming: Boolean
)

object PostCallSummaryStore {
    private const val PREFS = "expressive_post_call_summary"
    private const val KEY_NUMBER = "number"
    private const val KEY_DURATION = "duration"
    private const val KEY_DISCONNECT_TIME = "disconnect_time"
    private const val KEY_INCOMING = "incoming"
    private const val FRESHNESS_WINDOW_MS = 45_000L

    @JvmStatic
    fun recordDisconnect(
        context: Context,
        number: String?,
        connectTimeMillis: Long,
        isIncoming: Boolean
    ) {
        val clean = number?.trim().orEmpty()
        if (clean.isBlank() || !isEnabled(context)) return
        val now = System.currentTimeMillis()
        val durationSeconds = if (connectTimeMillis > 0L && now >= connectTimeMillis) {
            (now - connectTimeMillis) / 1000L
        } else 0L
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_NUMBER, clean)
            .putLong(KEY_DURATION, durationSeconds)
            .putLong(KEY_DISCONNECT_TIME, now)
            .putBoolean(KEY_INCOMING, isIncoming)
            .apply()
    }

    fun consumePending(context: Context): PostCallEvent? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val number = prefs.getString(KEY_NUMBER, null)
        val disconnectTime = prefs.getLong(KEY_DISCONNECT_TIME, 0L)
        val duration = prefs.getLong(KEY_DURATION, 0L)
        val incoming = prefs.getBoolean(KEY_INCOMING, false)
        prefs.edit().clear().apply()
        if (number.isNullOrBlank() || !isEnabled(context)) return null
        val elapsed = System.currentTimeMillis() - disconnectTime
        if (elapsed !in 0L..FRESHNESS_WINDOW_MS) return null
        return PostCallEvent(
            number = number,
            durationSeconds = duration,
            disconnectTimeMillis = disconnectTime,
            isIncoming = incoming
        )
    }

    fun isEnabled(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(PREF_POST_CALL_SUMMARY, true)
}

@Composable
internal fun PostCallSummarySheet(
    event: PostCallEvent,
    contact: Person?,
    onDismiss: () -> Unit,
    onCall: () -> Unit,
    onMessage: () -> Unit,
    onWhatsApp: () -> Unit,
    onSaveContact: () -> Unit,
    onRemind: () -> Unit,
    onRecordings: () -> Unit
) {
    val context = LocalContext.current
    val displayName = contact?.name?.takeIf { it.isNotBlank() } ?: event.number
    val saved = contact != null
    var recordingCount by remember(event.number) { mutableIntStateOf(0) }
    LaunchedEffect(event.number) {
        recordingCount = try {
            loadNumberRecordings(context, event.number).size
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
    }
    val statusSummary = if (event.durationSeconds > 0L) {
        stringResource(R.string.expressive_post_call_duration, DateUtils.formatElapsedTime(event.durationSeconds))
    } else {
        stringResource(R.string.expressive_call_ended)
    }

    DialerModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ContactAvatar(displayName, Modifier.size(72.dp), number = event.number)
                Text(
                    displayName,
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (saved && displayName != event.number) {
                    Text(
                        event.number,
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            textDirection = TextDirection.Ltr,
                            fontFeatureSettings = "tnum"
                        ),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                ) {
                    Text(
                        statusSummary,
                        Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelLargeEmphasized
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PostCallQuickTile(
                    icon = DialerSymbol.Phone,
                    label = stringResource(R.string.expressive_call),
                    primary = true,
                    modifier = Modifier.weight(1f),
                    onClick = onCall
                )
                PostCallQuickTile(
                    icon = DialerSymbol.Message,
                    label = stringResource(R.string.expressive_message),
                    modifier = Modifier.weight(1f),
                    onClick = onMessage
                )
                PostCallQuickTile(
                    icon = DialerSymbol.Bell,
                    label = stringResource(R.string.callback_reminder_remind_me),
                    modifier = Modifier.weight(1f),
                    onClick = onRemind
                )
                if (!saved) {
                    PostCallQuickTile(
                        icon = DialerSymbol.Add,
                        label = stringResource(R.string.expressive_save),
                        modifier = Modifier.weight(1f),
                        onClick = onSaveContact
                    )
                }
            }

            val rows = buildList {
                if (recordingCount > 0) {
                    add(Triple(
                        DialerSymbol.Record,
                        stringResource(R.string.expressive_post_call_recordings, recordingCount),
                        onRecordings
                    ))
                }
                add(Triple(
                    DialerSymbol.Message,
                    stringResource(R.string.expressive_whatsapp_message),
                    onWhatsApp
                ))
                add(Triple(
                    DialerSymbol.Block,
                    stringResource(R.string.expressive_report_spam),
                    {
                        onDismiss()
                        showCarrierBlockDialog(context, event.number, true)
                    }
                ))
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEachIndexed { index, (icon, label, action) ->
                    val destructive = icon == DialerSymbol.Block
                    Surface(
                        onClick = action,
                        shape = dialerGroupedShape(index == 0, index == rows.lastIndex),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = if (destructive) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface
                    ) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 54.dp)
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Symbol(icon, modifier = Modifier.size(20.dp))
                            Text(
                                label,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PostCallQuickTile(
    icon: DialerSymbol,
    label: String,
    modifier: Modifier,
    primary: Boolean = false,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    ExpressiveTile(
        onClick = onClick,
        modifier = modifier,
        restingRadius = 24.dp,
        pressedRadius = 14.dp,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 12.dp),
        color = if (primary) colors.primary else colors.surfaceContainerHigh,
        contentColor = if (primary) colors.onPrimary else colors.onSurface
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Symbol(icon, modifier = Modifier.size(22.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
