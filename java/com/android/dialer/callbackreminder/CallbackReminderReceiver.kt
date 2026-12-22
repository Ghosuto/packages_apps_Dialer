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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.android.dialer.common.concurrent.DialerExecutors

class CallbackReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            CallbackReminders.restoreAlarms(context)
            return
        }
        val reminder = CallbackReminders.keyFrom(intent)?.let { CallbackReminders.get(context, it) } ?: return
        when (intent.action) {
            ACTION_FIRE -> {
                val pending = goAsync()
                DialerExecutors.getLowPriorityThreadPool(context).execute {
                    try { CallbackReminderNotifier.show(context, reminder) }
                    finally { pending.finish() }
                }
            }
            ACTION_SNOOZE -> CallbackReminders.showConfirmation(context, CallbackReminders.snooze(context, reminder))
            ACTION_DISMISS -> CallbackReminders.cancel(context, reminder)
        }
    }

    internal companion object {
        const val ACTION_FIRE = "com.android.dialer.callbackreminder.FIRE"
        const val ACTION_SNOOZE = "com.android.dialer.callbackreminder.SNOOZE"
        const val ACTION_DISMISS = "com.android.dialer.callbackreminder.DISMISS"

        fun intent(context: Context, action: String, key: String): Intent =
            Intent(action, CallbackReminders.keyUri(key), context, CallbackReminderReceiver::class.java)
    }
}
