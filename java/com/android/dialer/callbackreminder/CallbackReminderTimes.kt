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

package com.android.dialer.callbackreminder

import androidx.annotation.StringRes
import com.android.dialer.R
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

private val EVENING = LocalTime.of(20, 0)
private val EVENING_CUTOFF = LocalTime.of(19, 0)
private val MORNING = LocalTime.of(9, 0)

internal enum class CallbackReminderPreset(@param:StringRes val label: Int, val isTimeOfDay: Boolean = false) {
    FIFTEEN_MINUTES(R.string.callback_reminder_fifteen_minutes),
    ONE_HOUR(R.string.callback_reminder_one_hour),
    TONIGHT(R.string.callback_reminder_tonight, isTimeOfDay = true),
    TOMORROW_MORNING(R.string.callback_reminder_tomorrow_morning, isTimeOfDay = true);

    fun timeFrom(now: ZonedDateTime): ZonedDateTime = when (this) {
        FIFTEEN_MINUTES -> now.plusMinutes(15)
        ONE_HOUR -> now.plusHours(1)
        TONIGHT -> now.with(EVENING)
        TOMORROW_MORNING -> now.plusDays(1).with(MORNING)
    }

    companion object {
        fun availableAt(now: ZonedDateTime): List<CallbackReminderPreset> = listOf(FIFTEEN_MINUTES, ONE_HOUR,
            if (now.toLocalTime() < EVENING_CUTOFF) TONIGHT else TOMORROW_MORNING)
    }
}

internal fun suggestedCustomTime(now: ZonedDateTime): ZonedDateTime =
    now.plusMinutes(90).truncatedTo(ChronoUnit.HOURS)
