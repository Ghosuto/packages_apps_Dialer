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

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.preference.ListPreference

@Composable
internal fun StylePreviewPickerSheet(
    pref: ListPreference,
    onDismiss: () -> Unit,
    onChanged: () -> Unit
) {
    val entries = pref.entries?.map { it.toString() }.orEmpty()
    val values = pref.entryValues?.map { it.toString() }.orEmpty()
    val options = entries.zip(values)
    val isIncoming = pref.key == "incoming_call_style"
    val haptic = LocalHapticFeedback.current

    DialerModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                pref.dialogTitle?.toString() ?: pref.title?.toString().orEmpty(),
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.headlineSmallEmphasized
            )
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isIncoming) 3 else 2),
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(options, key = { _, (_, value) -> value }) { _, (label, value) ->
                    val isSelected = pref.value == value
                    StylePreviewCard(
                        label = label,
                        styleValue = value,
                        isIncoming = isIncoming,
                        selected = isSelected,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (pref.callChangeListener(value)) {
                                pref.value = value
                                onChanged()
                            }
                            onDismiss()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun StylePreviewCard(
    label: String,
    styleValue: String,
    isIncoming: Boolean,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
        contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) colors.primary else colors.outlineVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (isIncoming) 0.72f else 0.68f)
                    .clip(RoundedCornerShape(16.dp))
            ) {
                if (isIncoming) IncomingStyleMiniature(styleValue)
                else CallerStyleMiniature(styleValue)

                if (selected) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
                        shape = CircleShape,
                        color = colors.primary,
                        contentColor = colors.onPrimary
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Symbol(DialerSymbol.Check, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
            Text(
                label,
                style = if (selected) MaterialTheme.typography.labelLargeEmphasized
                else MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CallerStyleMiniature(style: String) {
    val colors = MaterialTheme.colorScheme
    when (style) {
        CALLER_STYLE_NOS_REDESIGN -> {
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF1A1A1A), Color(0xFF0A0A0A))))
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Alex",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Serif
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.size(34.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF282828))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        "01:24",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 9.sp,
                        fontFamily = NdotFontFamily,
                        letterSpacing = 1.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(4) {
                            Box(Modifier.size(14.dp).clip(CircleShape).background(Color(0xFF2C2C2C)))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(Color(0xFF2C2C2C)))
                        Box(Modifier.width(32.dp).height(14.dp).clip(CircleShape).background(EndCallRed))
                        Box(Modifier.size(14.dp).clip(CircleShape).background(Color(0xFF2C2C2C)))
                    }
                }
            }
        }
        CALLER_STYLE_COLOROS17 -> {
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF264D6B), Color(0xFF142A3E))))
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(26.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
                    Spacer(Modifier.height(4.dp))
                    Text("Alex", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("01:24", color = Color.White.copy(alpha = 0.72f), fontSize = 8.sp)
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(3) {
                            Box(
                                Modifier.size(16.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.22f))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(16.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.22f)))
                        Box(Modifier.width(34.dp).height(16.dp).clip(CircleShape).background(EndCallRed))
                        Box(Modifier.size(16.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.22f)))
                    }
                }
            }
        }
        CALLER_STYLE_ONEUI9 -> {
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF394072), Color(0xFF1C2040))))
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(26.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
                    Spacer(Modifier.height(4.dp))
                    Text("Alex", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
                            .padding(vertical = 6.dp, horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        repeat(2) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                repeat(3) {
                                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.26f)))
                                }
                            }
                        }
                    }
                    Box(Modifier.size(20.dp).clip(CircleShape).background(EndCallRed))
                }
            }
        }
        CALLER_STYLE_HYPEROS -> {
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF425468), Color(0xFF232C37))))
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.25f)))
                    Spacer(Modifier.height(4.dp))
                    Text("Alex", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Light)
                    Text("01:24", color = Color.White.copy(alpha = 0.72f), fontSize = 8.sp)
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(3) {
                            Box(Modifier.size(16.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(16.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)))
                        Box(Modifier.size(16.dp).clip(CircleShape).background(EndCallRed))
                        Box(Modifier.size(16.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)))
                    }
                }
            }
        }
        CALLER_STYLE_COOKIE -> {
            Column(
                Modifier.fillMaxSize()
                    .background(colors.surfaceContainerHigh)
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Alex", color = colors.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.size(34.dp)
                            .clip(MaterialShapes.Cookie9Sided.toShape())
                            .background(colors.primaryContainer)
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(3) {
                            Box(
                                Modifier.width(20.dp).height(14.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(colors.surfaceContainerHighest)
                            )
                        }
                    }
                    Box(Modifier.width(54.dp).height(16.dp).clip(CircleShape).background(EndCallRed))
                }
            }
        }
        else -> {
            Column(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.65f), colors.surfaceContainerLowest)))
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Alex", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    Box(Modifier.width(28.dp).height(10.dp).clip(CircleShape).background(colors.primary))
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(3) {
                            Box(
                                Modifier.width(20.dp).height(14.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(colors.surfaceContainerHigh.copy(alpha = 0.85f))
                            )
                        }
                    }
                    Box(Modifier.width(54.dp).height(16.dp).clip(CircleShape).background(EndCallRed))
                }
            }
        }
    }
}

@Composable
private fun IncomingStyleMiniature(style: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize()
            .background(colors.surfaceContainerHigh)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(colors.primaryContainer))
            Spacer(Modifier.height(4.dp))
            Box(Modifier.width(34.dp).height(5.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = 0.4f)))
        }
        when (style) {
            "ios" -> {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(EndCallRed))
                    Box(Modifier.size(22.dp).clip(CircleShape).background(AnswerGreen))
                }
            }
            "google" -> {
                Box(
                    Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 2.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceContainerHighest),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(EndCallRed.copy(alpha = 0.7f)))
                        Box(Modifier.size(16.dp).clip(CircleShape).background(colors.primary))
                        Box(Modifier.size(8.dp).clip(CircleShape).background(AnswerGreen.copy(alpha = 0.7f)))
                    }
                }
            }
            else -> {
                Column(
                    Modifier.padding(bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(AnswerGreen.copy(alpha = 0.75f)))
                    Box(Modifier.size(20.dp).clip(CircleShape).background(colors.primary))
                    Box(Modifier.size(8.dp).clip(CircleShape).background(EndCallRed.copy(alpha = 0.75f)))
                }
            }
        }
    }
}
