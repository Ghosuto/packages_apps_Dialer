/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package com.android.dialer.expressive

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.android.dialer.R
import kotlin.math.abs
import kotlin.math.sin

private val GoogleSwipeThreshold = 88.dp
private val GoogleSwipeRed = Color(0xFFE53935)
private val GoogleSwipeGreen = Color(0xFF16A05D)
private val LocalGoogleSwipe = staticCompositionLocalOf<SpringSwipeState> {
    error("IncomingCallGoogleHandle must be inside IncomingCallGoogleSwipe")
}
private val LocalGoogleSwipeInput = staticCompositionLocalOf<Modifier> { Modifier }

@Composable
internal fun IncomingCallGoogleSwipe(
    enabled: Boolean,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    content: @Composable () -> Unit
) {
    val swipe = rememberSpringSwipeState()
    val threshold = with(LocalDensity.current) { GoogleSwipeThreshold.toPx() }
    val haptic = LocalHapticFeedback.current
    val answerLabel = stringResource(R.string.expressive_answer)
    val rejectLabel = stringResource(R.string.expressive_decline)
    val gestureLabel = stringResource(R.string.expressive_google_swipe_accessibility)
    val currentAnswer by rememberUpdatedState(onAnswer)
    val currentReject by rememberUpdatedState(onReject)

    LaunchedEffect(enabled) { if (!enabled) swipe.settle() }
    val pillInput = Modifier.semantics {
        contentDescription = gestureLabel
        role = Role.Button
        if (enabled) {
            onClick(answerLabel) { currentAnswer(); true }
            customActions = listOf(CustomAccessibilityAction(rejectLabel) { currentReject(); true })
        } else disabled()
    }.focusable(enabled).springSwipe(
        swipe, Orientation.Horizontal, threshold, enabled = enabled
    ) { action, velocity ->
        if (action != 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        swipe.settle(velocity = velocity)
        when (action) {
            -1 -> currentReject()
            1 -> currentAnswer()
        }
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalGoogleSwipe provides swipe,
            LocalGoogleSwipeInput provides pillInput,
            content = content)
    }
}

@Composable
internal fun IncomingCallGoogleHandle(
    enabled: Boolean,
    callerStyle: String = "",
    glassBackdrop: DialerGlassBackdrop? = null
) {
    val swipe = LocalGoogleSwipe.current
    val threshold = with(LocalDensity.current) { GoogleSwipeThreshold.toPx() }
    val progress = (abs(swipe.offset) / threshold).coerceIn(0f, 1f)
    val draggingLeft = swipe.offset < 0f
    val draggingRight = swipe.offset > 0f
    val feedbackVisible = enabled && (swipe.dragging || progress > .001f)
    val darkBackdrop = glassBackdrop != null ||
        callerStyle == CALLER_STYLE_COLOROS17 ||
        callerStyle == CALLER_STYLE_ONEUI9 ||
        callerStyle == CALLER_STYLE_NOS_REDESIGN
    val accent = when {
        draggingLeft -> GoogleSwipeRed
        draggingRight -> GoogleSwipeGreen
        else -> GoogleSwipeGreen
    }

    val idleTransition = rememberInfiniteTransition(label = "google swipe idle")
    val shimmerPhase by idleTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "google swipe shimmer"
    )
    val knobPulse by idleTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "google knob pulse"
    )
    val knobScale by animateFloatAsState(
        targetValue = if (feedbackVisible) 1f + 0.08f * progress else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 420f),
        label = "google knob scale"
    )

    val trackBase = when {
        glassBackdrop != null -> Color.Transparent
        darkBackdrop -> Color.White.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val trackBrush = when {
        draggingLeft -> Brush.horizontalGradient(
            listOf(GoogleSwipeRed.copy(alpha = .78f * progress), trackBase, trackBase))
        draggingRight -> Brush.horizontalGradient(
            listOf(trackBase, trackBase, GoogleSwipeGreen.copy(alpha = .78f * progress)))
        else -> Brush.horizontalGradient(listOf(trackBase, trackBase))
    }
    val labelColor = if (darkBackdrop) Color.White else MaterialTheme.colorScheme.onSurface
    val chevronBaseColor = if (darkBackdrop) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val icon = if (feedbackVisible && draggingLeft) DialerSymbol.EndCall else DialerSymbol.Phone
    val leftLabel = stringResource(R.string.expressive_decline)
    val rightLabel = stringResource(R.string.expressive_answer)
    val chevronAlpha = if (enabled && !feedbackVisible) 1f else (1f - progress * 3f).coerceIn(0f, 1f)

    val glassModifier = if (glassBackdrop != null) {
        Modifier.dialerGlass(
            backdrop = glassBackdrop,
            shape = CircleShape,
            blurRadius = 26.dp,
            tint = Color.White.copy(alpha = 0.14f),
            highlight = Color.White.copy(alpha = 0.30f)
        )
    } else {
        Modifier
    }

    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp)
        .height(82.dp)
        .then(glassModifier)
        .clip(CircleShape)
        .then(LocalGoogleSwipeInput.current)
        .graphicsLayer { alpha = if (enabled) 1f else .5f },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(trackBrush, cornerRadius = radius)
            if (feedbackVisible) {
                drawRoundRect(
                    Brush.horizontalGradient(
                        if (draggingLeft) listOf(accent.copy(alpha = .44f * progress), accent.copy(alpha = .06f))
                        else listOf(accent.copy(alpha = .06f), accent.copy(alpha = .44f * progress))
                    ),
                    topLeft = if (draggingLeft) Offset.Zero else Offset(size.width / 2f, 0f),
                    size = Size(size.width / 2f, size.height),
                    cornerRadius = radius
                )
            }
            if (chevronAlpha > 0.01f) {
                val centerX = size.width / 2f
                val centerY = size.height / 2f
                val chevHalfH = 5.dp.toPx()
                val chevW = 4.5.dp.toPx()
                val startOffset = 46.dp.toPx()
                val step = 10.dp.toPx()
                val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                for (i in 0..2) {
                    val phase = (shimmerPhase - i * 0.22f + 1f) % 1f
                    val wave = sin(phase * Math.PI).toFloat().coerceIn(0f, 1f)
                    val a = (0.14f + 0.56f * wave) * chevronAlpha

                    // Right-pointing answer chevrons
                    val rx = centerX + startOffset + i * step
                    if (rx < size.width - 76.dp.toPx()) {
                        val rPath = Path().apply {
                            moveTo(rx - chevW, centerY - chevHalfH)
                            lineTo(rx, centerY)
                            lineTo(rx - chevW, centerY + chevHalfH)
                        }
                        drawPath(rPath, GoogleSwipeGreen.copy(alpha = a), style = stroke)
                    }

                    // Left-pointing decline chevrons
                    val lx = centerX - startOffset - i * step
                    if (lx > 76.dp.toPx()) {
                        val lPath = Path().apply {
                            moveTo(lx + chevW, centerY - chevHalfH)
                            lineTo(lx, centerY)
                            lineTo(lx + chevW, centerY + chevHalfH)
                        }
                        drawPath(lPath, chevronBaseColor.copy(alpha = a * 0.72f), style = stroke)
                    }
                }
            }
            // Subtle pulsing halo around knob while ringing
            if (enabled && !feedbackVisible) {
                val haloR = 32.dp.toPx() + 6.dp.toPx() * knobPulse
                drawCircle(
                    color = GoogleSwipeGreen.copy(alpha = 0.28f * (1f - knobPulse * 0.65f)),
                    radius = haloR,
                    center = Offset(size.width / 2f, size.height / 2f),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }
            drawRoundRect(
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (darkBackdrop) .36f else .22f),
                        Color.White.copy(alpha = if (darkBackdrop) .12f else .08f)
                    )
                ),
                style = Stroke(width = 1.1.dp.toPx()),
                cornerRadius = radius
            )
        }
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                leftLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = labelColor.copy(alpha = if (draggingRight) (1f - progress * 0.65f) else 0.94f)
            )
            Text(
                rightLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = labelColor.copy(alpha = if (draggingLeft) (1f - progress * 0.65f) else 0.94f)
            )
        }
        Surface(
            Modifier.size(64.dp).graphicsLayer {
                translationX = swipe.offset
                scaleX = knobScale
                scaleY = knobScale
            },
            shape = CircleShape,
            color = Color.White,
            contentColor = accent,
            shadowElevation = if (feedbackVisible) 6.dp else 3.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Symbol(icon, description = if (draggingLeft) leftLabel else rightLabel,
                    modifier = Modifier.size(30.dp).incomingCallShake(enabled && !feedbackVisible))
            }
        }
    }
}
