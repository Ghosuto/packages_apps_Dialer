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

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.fragment.app.FragmentActivity
import com.android.dialer.app.MainComponent
import com.android.dialer.app.calllog.CallLogNotificationsService
import com.android.dialer.callintent.CallInitiationType
import com.android.dialer.callintent.CallIntentBuilder
import com.android.dialer.expressive.DialerExpressiveTheme
import com.android.dialer.main.impl.MainActivity
import com.android.dialer.precall.PreCall
import com.android.dialer.sip.SipAccounts
import com.android.dialer.util.DialerUtils
import com.android.dialer.util.IntentUtil

class CallbackReminderActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == ACTION_PICK) {
            showPicker()
            return
        }
        CallbackReminders.keyFrom(intent)?.let { CallbackReminders.get(this, it) }?.let { reminder ->
            CallbackReminders.cancel(this, reminder)
            when (intent.action) {
                ACTION_CALL -> call(reminder.number)
                ACTION_MESSAGE -> launch(IntentUtil.getSendSmsIntent(reminder.number))
                ACTION_OPEN -> launch(MainComponent.getShowCallLogIntent(this))
            }
        }
        finish()
    }

    private fun showPicker() {
        val number = intent.getStringExtra(EXTRA_NUMBER)
        if (number == null || !CallbackReminders.canRemind(this, number)) {
            finish()
            return
        }
        val name = intent.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: number
        setContent {
            DialerExpressiveTheme {
                CallbackReminderSheet(name, remember { CallbackReminders.findPending(this, number) },
                    onPick = { time ->
                        CallbackReminders.showConfirmation(this, CallbackReminders.schedule(this, number, name, time))
                        intent.data?.let {
                            CallLogNotificationsService.createCancelSingleMissedCallPendingIntent(this, it).send()
                        }
                        finish()
                    },
                    onCancelReminder = { CallbackReminders.cancelForNumber(this, number); finish() },
                    onDismiss = { finish() })
            }
        }
    }

    private fun call(number: String) {
        if (SipAccounts.isAddress(number)) {
            val address = if (number.startsWith("sip", ignoreCase = true) && ':' in number) Uri.parse(number)
                else Uri.fromParts("sip", number, null)
            launch(Intent(Intent.ACTION_DIAL, address, this, MainActivity::class.java))
        } else {
            launch(PreCall.getIntent(this, CallIntentBuilder(number, CallInitiationType.Type.MISSED_CALL_NOTIFICATION)))
        }
    }

    private fun launch(intent: Intent) =
        DialerUtils.startActivityWithErrorToast(this, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    companion object {
        internal const val ACTION_CALL = "com.android.dialer.callbackreminder.CALL"
        internal const val ACTION_MESSAGE = "com.android.dialer.callbackreminder.MESSAGE"
        internal const val ACTION_OPEN = "com.android.dialer.callbackreminder.OPEN"
        private const val ACTION_PICK = "com.android.dialer.callbackreminder.PICK"
        private const val EXTRA_NUMBER = "number"
        private const val EXTRA_NAME = "name"

        internal fun intent(context: Context, action: String, key: String): Intent =
            Intent(action, CallbackReminders.keyUri(key), context, CallbackReminderActivity::class.java)

        @JvmStatic
        fun createPickPendingIntent(context: Context, number: String, name: String?, callUri: Uri?): PendingIntent =
            PendingIntent.getActivity(context, 0,
                Intent(ACTION_PICK, callUri, context, CallbackReminderActivity::class.java)
                    .putExtra(EXTRA_NUMBER, number).putExtra(EXTRA_NAME, name),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
