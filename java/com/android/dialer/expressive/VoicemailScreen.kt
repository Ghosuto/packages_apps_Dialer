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

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract.PhoneLookup
import android.provider.VoicemailContract.Voicemails
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.android.dialer.R
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.*
import kotlin.math.abs

data class VoiceMessage(
    val id: Long,
    val number: String,
    val name: String?,
    val date: Long,
    val duration: Long,
    val transcript: String,
    val available: Boolean
) {
    val uri: Uri get() = ContentUris.withAppendedId(Voicemails.CONTENT_URI, id)
}

private fun lookupContactName(context: Context, number: String): String? {
    if (number.isBlank() || number == "Unknown") return null
    return try {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        context.contentResolver.query(
            uri,
            arrayOf(PhoneLookup.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.takeIf { it.isNotBlank() }
            } else null
        }
    } catch (_: Exception) {
        null
    }
}

private val VOICEMAIL_SPEEDS = listOf(1f, 1.5f, 2f)

private fun formatSpeed(speed: Float): String = when (speed) {
    1f -> "1×"
    1.5f -> "1.5×"
    else -> "2×"
}

private fun applyVoicemailAudioOutput(audioManager: AudioManager?, useSpeaker: Boolean) {
    if (audioManager == null) return
    runCatching {
        if (useSpeaker) {
            audioManager.mode = AudioManager.MODE_NORMAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            }
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        } else {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val earpiece = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                if (earpiece != null) {
                    audioManager.setCommunicationDevice(earpiece)
                }
            }
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        }
    }
}

private fun releaseVoicemailAudioOutput(audioManager: AudioManager?) {
    if (audioManager == null) return
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        }
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = false
        audioManager.mode = AudioManager.MODE_NORMAL
    }
}

@Composable
fun VoicemailScreen(
    onCallVoicemail: () -> Unit = {},
    onSettings: () -> Unit,
    onCall: (String) -> Unit = {},
    bottomInset: Dp = 0.dp
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var messages by remember { mutableStateOf<List<VoiceMessage>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var unavailable by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var activeId by remember { mutableStateOf<Long?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf<Long?>(null) }
    var playbackError by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var useSpeaker by remember { mutableStateOf(true) }
    var speedIndex by remember { mutableIntStateOf(0) }
    val playbackSpeed = VOICEMAIL_SPEEDS[speedIndex]

    var currentPositionMs by remember { mutableIntStateOf(0) }
    var totalDurationMs by remember { mutableIntStateOf(0) }
    var isUserSeeking by remember { mutableStateOf(false) }
    var seekPositionMs by remember { mutableFloatStateOf(0f) }

    fun stopPlayback(fullReset: Boolean = true) {
        val previous = player
        player = null
        isPlaying = false
        preparing = null
        if (fullReset) {
            activeId = null
            currentPositionMs = 0
            totalDurationMs = 0
            isUserSeeking = false
            seekPositionMs = 0f
        }
        previous?.setOnPreparedListener(null)
        previous?.setOnCompletionListener(null)
        previous?.setOnErrorListener(null)
        try {
            if (previous?.isPlaying == true) {
                previous.stop()
            }
            previous?.release()
        } catch (_: Exception) {}
        releaseVoicemailAudioOutput(audioManager)
    }

    fun deleteMessage(message: VoiceMessage) {
        if (activeId == message.id) {
            stopPlayback(fullReset = true)
        }
        messages = messages.filter { it.id != message.id }
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                val values = ContentValues().apply {
                    put(Voicemails.DELETED, "1")
                }
                appContext.contentResolver.update(message.uri, values, null, null)
                appContext.contentResolver.delete(message.uri, null, null)
            } catch (_: Exception) {}
        }
    }

    fun shareMessage(message: VoiceMessage) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, message.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.expressive_voicemail_share)))
        } catch (_: Exception) {
            Toast.makeText(context, R.string.expressive_voicemail_share_failed, Toast.LENGTH_LONG).show()
        }
    }

    fun startPlayback(message: VoiceMessage, speaker: Boolean, seekToMs: Int = 0) {
        stopPlayback(fullReset = true)
        activeId = message.id
        preparing = message.id
        playbackError = false
        totalDurationMs = (message.duration * 1000).toInt().coerceAtLeast(1000)
        applyVoicemailAudioOutput(audioManager, speaker)
        try {
            val next = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(if (speaker) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(context, message.uri)
                setOnPreparedListener { mp ->
                    if (player === mp && activeId == message.id) {
                        if (seekToMs > 0) runCatching { mp.seekTo(seekToMs) }
                        runCatching { mp.playbackParams = mp.playbackParams.setSpeed(VOICEMAIL_SPEEDS[speedIndex]) }
                        mp.start()
                        isPlaying = true
                        preparing = null
                        if (mp.duration > 0) {
                            totalDurationMs = mp.duration
                        }
                    }
                }
                setOnCompletionListener { mp ->
                    if (player === mp) {
                        isPlaying = false
                        currentPositionMs = 0
                        seekPositionMs = 0f
                        try {
                            mp.seekTo(0)
                        } catch (_: Exception) {}
                    }
                }
                setOnErrorListener { failed, _, _ ->
                    if (player === failed) {
                        stopPlayback(fullReset = true)
                        playbackError = true
                    }
                    true
                }
                prepareAsync()
            }
            player = next
        } catch (_: Exception) {
            stopPlayback(fullReset = true)
            playbackError = true
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            val p = player
            if (p != null && !isUserSeeking) {
                try {
                    if (p.isPlaying) {
                        currentPositionMs = p.currentPosition
                        if (p.duration > 0) {
                            totalDurationMs = p.duration
                        }
                    }
                } catch (_: Exception) {}
            }
            delay(100)
        }
    }

    val lifecycleOwner = LocalView.current.findViewTreeLifecycleOwner()
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopPlayback(fullReset = true)
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
            stopPlayback(fullReset = true)
        }
    }

    DisposableEffect(context) {
        com.android.dialer.localvoicemail.LocalVoicemailManager.retryPendingVoicemails(context)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        context.contentResolver.registerContentObserver(Voicemails.CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }

    LaunchedEffect(revision) {
        try {
            messages = withContext(Dispatchers.IO) {
                buildList {
                    val selection = "${Voicemails.DELETED} = 0 OR ${Voicemails.DELETED} IS NULL"
                    context.contentResolver.query(
                        Voicemails.CONTENT_URI,
                        arrayOf(
                            Voicemails._ID,
                            Voicemails.NUMBER,
                            Voicemails.DATE,
                            Voicemails.DURATION,
                            Voicemails.TRANSCRIPTION,
                            Voicemails.HAS_CONTENT
                        ),
                        selection,
                        null,
                        "${Voicemails.DATE} DESC"
                    )?.use { c ->
                        val nameCache = HashMap<String, String?>()
                        while (c.moveToNext()) {
                            val id = c.getLong(0)
                            val number = c.getString(1).orEmpty()
                            val date = c.getLong(2)
                            val duration = c.getLong(3)
                            val transcript = c.getString(4).orEmpty()
                            val available = c.getInt(5) != 0
                            val name = nameCache.getOrPut(number) { lookupContactName(context, number) }
                            add(VoiceMessage(id, number, name, date, duration, transcript, available))
                        }
                    }
                }
            }
            unavailable = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            unavailable = true
        } finally {
            loading = false
        }
    }

    if (loading) {
        ExpressiveLoading(stringResource(R.string.expressive_loading))
        return
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 24.dp + bottomInset),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (messages.isEmpty() || unavailable) item {
            EmptyDialerState(
                DialerSymbol.Voicemail,
                stringResource(R.string.expressive_no_voicemail),
                stringResource(R.string.expressive_voicemail_body),
                stringResource(R.string.expressive_settings),
                onSettings
            )
        }

        itemsIndexed(messages, key = { _, it -> it.id }) { index, message ->
            val isCurrentActive = activeId == message.id
            val cardShape = rememberAnimatedGroupedShape(index == 0, index == messages.lastIndex, isCurrentActive)
            val cardColor by animateColorAsState(
                if (isCurrentActive) MaterialTheme.colorScheme.surfaceContainer
                else MaterialTheme.colorScheme.surfaceContainerLow,
                MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "voicemail card color"
            )
            val title = message.name
                ?: message.number.takeIf { it.isNotBlank() && it != "Unknown" }
                ?: stringResource(R.string.expressive_unknown)
            val callableNumber = message.number.takeIf { it.isNotBlank() && it != "Unknown" }
            val swipe = rememberSpringSwipeState()
            val currentMessage by rememberUpdatedState(message)

            BoxWithConstraints(Modifier.fillMaxWidth().animateItem(placementSpec = null).clip(cardShape)) {
                val width = with(density) { maxWidth.toPx() }
                val threshold = with(density) { (maxWidth * .3f).coerceIn(72.dp, 112.dp).toPx() }
                val direction = swipeDirection(swipe.distance, threshold, positiveEnabled = false, negativeEnabled = true)
                LaunchedEffect(direction) {
                    if (swipe.dragging && direction != 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                val progress = (abs(swipe.offset) / threshold).coerceIn(0f, 1f)
                val actionScale by animateFloatAsState(if (direction != 0) 1.08f else .9f,
                    MaterialTheme.motionScheme.fastSpatialSpec(), label = "voicemail swipe feedback")
                if (progress > 0f && swipe.offset < 0f) {
                    Surface(
                        Modifier.matchParentSize(),
                        shape = cardShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ) {
                        Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
                            Column(
                                Modifier.align(AbsoluteAlignment.CenterRight)
                                    .graphicsLayer { alpha = progress; scaleX = actionScale; scaleY = actionScale }
                                    .clearAndSetSemantics {},
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Symbol(DialerSymbol.Delete)
                                Text(stringResource(R.string.expressive_delete), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth()
                        .springSwipe(
                            swipe,
                            Orientation.Horizontal,
                            threshold,
                            positiveEnabled = false,
                            negativeEnabled = true
                        ) { action, velocity ->
                            if (action == -1) {
                                swipe.settle(-width, velocity) { deleteMessage(currentMessage) }
                            } else {
                                swipe.settle(velocity = velocity)
                            }
                        }
                        .graphicsLayer { translationX = swipe.offset },
                    shape = cardShape,
                    color = cardColor
                ) {
                Column(
                    Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ContactAvatar(
                            title,
                            number = if (message.number != "Unknown") message.number else ""
                        )
                        Column(Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleMediumEmphasized)

                            val subtitle = buildString {
                                if (message.name != null && message.number.isNotBlank() && message.number != "Unknown") {
                                    append(message.number)
                                    append(" · ")
                                }
                                append(DateUtils.getRelativeTimeSpanString(message.date))
                                append(" · ")
                                append(DateUtils.formatElapsedTime(message.duration))
                            }
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (message.transcript.isNotBlank()) {
                        Text(message.transcript, style = MaterialTheme.typography.bodyMedium)
                    }

                    AnimatedVisibility(
                        visible = isCurrentActive,
                        enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec(), expandFrom = Alignment.Top) +
                            fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec(), shrinkTowards = Alignment.Top) +
                            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
                    ) {
                        val effectiveTotal = if (totalDurationMs > 0) {
                            totalDurationMs
                        } else {
                            (message.duration * 1000).toInt().coerceAtLeast(1000)
                        }
                        val currentPos = if (isUserSeeking) seekPositionMs.toInt() else currentPositionMs

                        Column(Modifier.fillMaxWidth()) {
                            Slider(
                                value = currentPos.coerceIn(0, effectiveTotal).toFloat(),
                                onValueChange = { newPos ->
                                    isUserSeeking = true
                                    seekPositionMs = newPos
                                },
                                onValueChangeFinished = {
                                    val targetMs = seekPositionMs.toInt()
                                    try {
                                        player?.seekTo(targetMs)
                                        currentPositionMs = targetMs
                                    } catch (_: Exception) {}
                                    isUserSeeking = false
                                },
                                valueRange = 0f..effectiveTotal.toFloat(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    DateUtils.formatElapsedTime((currentPos / 1000).toLong()),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    DateUtils.formatElapsedTime((effectiveTotal / 1000).toLong()),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = {
                                if (preparing != null) return@FilledTonalButton
                                if (isCurrentActive && player != null) {
                                    if (isPlaying) {
                                        try {
                                            player?.pause()
                                            isPlaying = false
                                            releaseVoicemailAudioOutput(audioManager)
                                        } catch (_: Exception) {
                                            stopPlayback(fullReset = true)
                                        }
                                    } else {
                                        try {
                                            applyVoicemailAudioOutput(audioManager, useSpeaker)
                                            runCatching {
                                                player?.let { it.playbackParams = it.playbackParams.setSpeed(playbackSpeed) }
                                            }
                                            player?.start()
                                            isPlaying = true
                                        } catch (_: Exception) {
                                            stopPlayback(fullReset = true)
                                        }
                                    }
                                } else {
                                    startPlayback(message, useSpeaker)
                                }
                            },
                            enabled = message.available
                        ) {
                            Symbol(
                                if (isCurrentActive && isPlaying) DialerSymbol.Pause
                                else DialerSymbol.Play
                            )
                            Text(
                                stringResource(
                                    if (isCurrentActive && isPlaying) R.string.expressive_pause
                                    else R.string.expressive_play
                                ),
                                Modifier.padding(start = 8.dp)
                            )
                        }

                        if (isCurrentActive) {
                            val speedLabel = formatSpeed(playbackSpeed)
                            val speedDescription = stringResource(R.string.expressive_voicemail_speed, speedLabel)
                            FilledTonalButton(
                                modifier = Modifier.heightIn(min = 48.dp).semantics {
                                    contentDescription = speedDescription
                                },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                onClick = {
                                    speedIndex = (speedIndex + 1) % VOICEMAIL_SPEEDS.size
                                    val nextSpeed = VOICEMAIL_SPEEDS[speedIndex]
                                    runCatching {
                                        player?.let { mp ->
                                            val wasPlaying = mp.isPlaying
                                            mp.playbackParams = mp.playbackParams.setSpeed(nextSpeed)
                                            if (!wasPlaying && mp.isPlaying) mp.pause()
                                        }
                                    }
                                }
                            ) {
                                Text(speedLabel, style = MaterialTheme.typography.labelLargeEmphasized)
                            }

                            FilledTonalIconButton(
                                modifier = Modifier.size(48.dp),
                                shape = CircleShape,
                                onClick = {
                                    val nextSpeaker = !useSpeaker
                                    useSpeaker = nextSpeaker
                                    if (isPlaying) {
                                        val resumeAt = runCatching { player?.currentPosition ?: currentPositionMs }.getOrDefault(currentPositionMs)
                                        startPlayback(message, nextSpeaker, seekToMs = resumeAt)
                                    } else {
                                        applyVoicemailAudioOutput(audioManager, nextSpeaker)
                                    }
                                },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = if (useSpeaker) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = if (useSpeaker) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurface
                                )
                            ) {
                                Symbol(
                                    if (useSpeaker) DialerSymbol.Speaker else DialerSymbol.Phone,
                                    stringResource(if (useSpeaker) R.string.expressive_speaker else R.string.expressive_earpiece)
                                )
                            }
                        }

                        if (callableNumber != null) {
                            FilledTonalIconButton(
                                modifier = Modifier.size(48.dp),
                                shape = CircleShape,
                                onClick = {
                                    stopPlayback(fullReset = true)
                                    onCall(callableNumber)
                                }
                            ) {
                                Symbol(DialerSymbol.Phone, stringResource(R.string.expressive_call_person, title))
                            }
                        }

                        if (message.available) {
                            FilledTonalIconButton(
                                modifier = Modifier.size(48.dp),
                                shape = CircleShape,
                                onClick = { shareMessage(message) }
                            ) {
                                Symbol(DialerSymbol.Share, stringResource(R.string.expressive_voicemail_share))
                            }
                        }

                        FilledTonalIconButton(
                            modifier = Modifier.size(48.dp),
                            shape = CircleShape,
                            onClick = { deleteMessage(message) },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Symbol(DialerSymbol.Delete, stringResource(R.string.expressive_delete))
                        }
                    }

                    if (!message.available) {
                        Text(
                            stringResource(R.string.expressive_voicemail_download),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                }
            }
        }

        if (playbackError) item {
            Text(
                stringResource(R.string.expressive_playback_failed),
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
