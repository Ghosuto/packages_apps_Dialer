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
 * limitations under the License.
 */

package com.android.dialer.sip

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.android.dialer.R

class SipRegistrationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = runCatching { SipAccounts.load(this) }.getOrNull()
        if (settings == null || !settings.receiveCalls || settings.accounts.none { it.enabled }) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, getString(R.string.sip_title), NotificationManager.IMPORTANCE_LOW
        ))
        val openSettings = PendingIntent.getActivity(this, 0,
            Intent(this, SipSettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        try {
            startForeground(NOTIFICATION_ID, Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_ms_call_24)
                .setContentTitle(getString(R.string.sip_title))
                .setContentText(getString(R.string.sip_listening))
                .setContentIntent(openSettings)
                .setOngoing(true)
                .build())
            SipAccounts.syncTelecom(this, settings)
            SipEngine.configure(this, settings, receive = true)
        } catch (error: RuntimeException) {
            Log.w("DialerSip", "Could not start background SIP registration", error)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        val settings = runCatching { SipAccounts.load(this) }.getOrDefault(SipSettings())
        SipEngine.configure(this, settings, receive = false)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "sip_accounts"
        private const val NOTIFICATION_ID = 2310

        internal fun sync(context: Context, settings: SipSettings, previous: SipSettings? = null) {
            SipAccounts.syncTelecom(context, settings, previous)
            val service = Intent(context, SipRegistrationService::class.java)
            if (settings.receiveCalls && settings.accounts.any { it.enabled }) {
                context.startForegroundService(service)
            } else {
                context.stopService(service)
                SipEngine.configure(context, settings, receive = false)
            }
        }
    }
}

class SipBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            runCatching {
                val settings = SipAccounts.load(context)
                if (settings.receiveCalls && settings.accounts.any { it.enabled }) {
                    context.startForegroundService(Intent(context, SipRegistrationService::class.java))
                }
            }.onFailure { Log.w("DialerSip", "Could not restore SIP registration", it) }
        }
    }
}
