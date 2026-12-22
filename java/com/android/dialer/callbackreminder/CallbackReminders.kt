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

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.telephony.PhoneNumberUtils
import android.text.format.DateUtils
import android.widget.Toast
import androidx.core.os.UserManagerCompat
import com.android.dialer.R
import com.android.dialer.expressive.recentNumberKey
import com.android.dialer.location.GeoUtil
import org.json.JSONException
import org.json.JSONObject

data class CallbackReminder(val key: String, val number: String, val name: String, val time: Long)

object CallbackReminders {
    private const val PREFERENCES = "callback_reminders"
    private const val SNOOZE_MILLIS = 15 * DateUtils.MINUTE_IN_MILLIS

    fun canRemind(context: Context, number: String?): Boolean =
        !number.isNullOrBlank() && UserManagerCompat.isUserUnlocked(context)

    fun schedule(context: Context, number: String, name: String, time: Long): CallbackReminder {
        cancelForNumber(context, number)
        val key = recentNumberKey(number, GeoUtil.getCurrentCountryIso(context)).ifBlank { number }
        val reminder = CallbackReminder(key, number, name.ifBlank { number }, time)
        preferences(context).edit().putString(key, encode(reminder)).apply()
        setAlarm(context, reminder)
        return reminder
    }

    fun snooze(context: Context, reminder: CallbackReminder): CallbackReminder =
        schedule(context, reminder.number, reminder.name, System.currentTimeMillis() + SNOOZE_MILLIS)

    fun findPending(context: Context, number: String): CallbackReminder? {
        if (!canRemind(context, number)) return null
        val now = System.currentTimeMillis()
        return matching(context, number).firstOrNull { it.time > now }
    }

    fun cancelForNumber(context: Context, number: String) {
        if (!canRemind(context, number)) return
        matching(context, number).forEach { cancel(context, it) }
    }

    fun cancel(context: Context, reminder: CallbackReminder) {
        preferences(context).edit().remove(reminder.key).apply()
        context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context, reminder.key))
        CallbackReminderNotifier.cancel(context, reminder)
    }

    internal fun restoreAlarms(context: Context) {
        if (UserManagerCompat.isUserUnlocked(context)) all(context).forEach { setAlarm(context, it) }
    }

    internal fun get(context: Context, key: String): CallbackReminder? =
        if (!UserManagerCompat.isUserUnlocked(context)) null
        else decode(key, preferences(context).all[key])

    fun showConfirmation(context: Context, reminder: CallbackReminder) {
        Toast.makeText(context, context.getString(R.string.callback_reminder_set,
            formatTime(context, reminder.time)), Toast.LENGTH_LONG).show()
    }

    internal fun formatTime(context: Context, time: Long): String = DateUtils.formatDateTime(context, time,
        if (DateUtils.isToday(time)) DateUtils.FORMAT_SHOW_TIME
        else DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL)

    private fun setAlarm(context: Context, reminder: CallbackReminder) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = alarmIntent(context, reminder.key)
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.time, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, reminder.time, intent)
        }
    }

    private fun alarmIntent(context: Context, key: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, CallbackReminderReceiver.intent(context, CallbackReminderReceiver.ACTION_FIRE, key),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    internal fun keyUri(key: String): Uri = Uri.fromParts("callback-reminder", key, null)

    internal fun keyFrom(intent: Intent): String? =
        intent.data?.takeIf { it.scheme == "callback-reminder" }?.schemeSpecificPart

    private fun matching(context: Context, number: String): List<CallbackReminder> {
        val reminders = all(context)
        if (reminders.isEmpty()) return reminders
        val country = GeoUtil.getCurrentCountryIso(context)
        val key = recentNumberKey(number, country).ifBlank { number }
        return reminders.filter { it.key == key || isSamePhoneNumber(it.number, number, country) }
    }

    private fun isSamePhoneNumber(first: String, second: String, country: String): Boolean =
        !PhoneNumberUtils.isUriNumber(first) && !PhoneNumberUtils.isUriNumber(second) &&
            PhoneNumberUtils.areSamePhoneNumber(first, second, country)

    private fun all(context: Context): List<CallbackReminder> =
        preferences(context).all.mapNotNull { (key, value) -> decode(key, value) }

    private fun encode(reminder: CallbackReminder): String = JSONObject()
        .put("number", reminder.number).put("name", reminder.name).put("time", reminder.time).toString()

    private fun decode(key: String, value: Any?): CallbackReminder? = try {
        (value as? String)?.let(::JSONObject)?.let {
            CallbackReminder(key, it.getString("number"), it.getString("name"), it.getLong("time"))
        }
    } catch (_: JSONException) {
        null
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
