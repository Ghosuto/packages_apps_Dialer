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

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.provider.CallLog.Calls
import android.telephony.PhoneNumberUtils
import androidx.annotation.WorkerThread
import com.android.dialer.R
import com.android.dialer.app.calllog.CallLogNotificationsQueryHelper
import com.android.dialer.app.contactinfo.ContactPhotoLoader
import com.android.dialer.common.LogUtil
import com.android.dialer.notification.DialerNotificationManager
import com.android.dialer.notification.NotificationChannelId
import com.android.dialer.sip.SipAccounts
import com.android.dialer.theme.base.ThemeComponent

internal object CallbackReminderNotifier {
    private const val NOTIFICATION_ID = 1

    @WorkerThread
    fun show(context: Context, reminder: CallbackReminder) {
        val contact = try {
            CallLogNotificationsQueryHelper.getInstance(context)
                .getContactInfo(reminder.number, Calls.PRESENTATION_ALLOWED, null)
        } catch (e: RuntimeException) {
            LogUtil.e("CallbackReminderNotifier.show", "contact lookup failed", e)
            null
        }
        val formattedNumber = contact?.formattedNumber?.takeIf { it.isNotBlank() } ?: reminder.number
        val name = contact?.name?.takeIf { it.isNotBlank() && it != formattedNumber && it != reminder.number }
            ?: reminder.name.takeIf { it != reminder.number } ?: formattedNumber

        val publicVersion = builder(context)
            .setContentTitle(context.getString(R.string.callback_reminder_title)).build()
        val notification = builder(context)
            .setContentTitle(context.getString(R.string.callback_reminder_call_back, name))
            .setPublicVersion(publicVersion)
            .setContentIntent(activity(context, CallbackReminderActivity.ACTION_OPEN, reminder))
            .setDeleteIntent(broadcast(context, CallbackReminderReceiver.ACTION_DISMISS, reminder))
            .addAction(action(context, R.drawable.ic_ms_call_24, R.string.expressive_call,
                activity(context, CallbackReminderActivity.ACTION_CALL, reminder)))
        if (name != formattedNumber) notification.setContentText(PhoneNumberUtils.createTtsSpannable(formattedNumber))
        if (!SipAccounts.isAddress(reminder.number)) {
            notification.addAction(action(context, R.drawable.ic_ms_chat_24, R.string.expressive_message,
                activity(context, CallbackReminderActivity.ACTION_MESSAGE, reminder)))
        }
        notification.addAction(action(context, R.drawable.ic_ms_notifications_24, R.string.callback_reminder_snooze,
            broadcast(context, CallbackReminderReceiver.ACTION_SNOOZE, reminder)))
        contact?.let { notification.setLargeIcon(ContactPhotoLoader(context, it).loadPhotoIcon()) }

        if (CallbackReminders.get(context, reminder.key) != reminder) return
        DialerNotificationManager.notify(context, tag(reminder), NOTIFICATION_ID, notification.build())
    }

    fun cancel(context: Context, reminder: CallbackReminder) =
        DialerNotificationManager.cancel(context, tag(reminder), NOTIFICATION_ID)

    private fun tag(reminder: CallbackReminder) = "callback_reminder:${reminder.key}"

    private fun builder(context: Context) =
        Notification.Builder(context, NotificationChannelId.CALLBACK_REMINDER)
            .setSmallIcon(R.drawable.ic_ms_call_24)
            .setColor(ThemeComponent.get(context).theme().colorCallNotificationBackground)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setShowWhen(true)

    private fun action(context: Context, icon: Int, label: Int, intent: PendingIntent) =
        Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), intent).build()

    private fun activity(context: Context, action: String, reminder: CallbackReminder) =
        PendingIntent.getActivity(context, 0, CallbackReminderActivity.intent(context, action, reminder.key),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun broadcast(context: Context, action: String, reminder: CallbackReminder) =
        PendingIntent.getBroadcast(context, 0, CallbackReminderReceiver.intent(context, action, reminder.key),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}
