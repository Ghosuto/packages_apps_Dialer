/* Copyright (C) 2026 Lunaris AOSP
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 */
package com.android.dialer.voip

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.service.notification.StatusBarNotification
import android.util.Log
import android.widget.Toast
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class VoipAction(val title: String, val intent: PendingIntent)

internal data class VoipCall(
    val key: String,
    val token: String,
    val packageName: String,
    val uid: Int,
    val appName: String,
    val caller: String,
    val incoming: Boolean,
    val ongoing: Boolean,
    val date: Long,
    val notificationTime: Long,
    val actions: List<VoipAction>,
    val contentIntent: PendingIntent?,
    val contactUri: String?,
    val avatar: Bitmap? = null,
    val recordingEligible: Boolean = !incoming,
) {
    val fromClone get() = UserHandle.getUserHandleForUid(uid) != Process.myUserHandle()
}

internal object VoipCalls {
    const val ENABLED = "universal_voip_calls"
    const val RECORDING_ENABLED = "voip_call_recording"
    const val AUTO_RECORDING_ENABLED = "voip_auto_call_recording"
    val apps = mapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.google.android.apps.tachyon" to "Google Meet",
        "com.google.android.apps.meetings" to "Google Meet",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram",
        "com.facebook.orca" to "Messenger",
    )
    private val mutableCalls = MutableStateFlow<List<VoipCall>>(emptyList())
    val calls = mutableCalls.asStateFlow()
    fun preferences(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context)
    fun enabled(context: Context) = preferences(context).getBoolean(ENABLED, false)
    fun recordingEnabled(context: Context) =
        enabled(context) && preferences(context).getBoolean(RECORDING_ENABLED, false)
    fun autoRecordingEnabled(context: Context) =
        recordingEnabled(context) && preferences(context).getBoolean(AUTO_RECORDING_ENABLED, false)
    fun hasNotificationAccess(context: Context) =
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(
            ComponentName(context, VoipNotificationListener::class.java))
    fun find(token: String?) = calls.value.firstOrNull { it.token == token }
    fun replace(calls: List<VoipCall>) { mutableCalls.value = calls }

    fun openApp(context: Context, packageName: String) {
        if (!enabled(context) || packageName !in apps) return
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: throw IllegalStateException("Calling app is unavailable")
            context.startActivity(intent)
        } catch (_: RuntimeException) {
            Toast.makeText(context, com.android.dialer.R.string.voip_action_failed, Toast.LENGTH_LONG).show()
        }
    }

    fun supportsUser(context: Context, user: UserHandle): Boolean {
        if (user == Process.myUserHandle()) return true
        if (user !in context.getSystemService(UserManager::class.java).userProfiles) return false
        return context.createPackageContextAsUser("android", 0, user)
            .getSystemService(UserManager::class.java).isCloneProfile
    }

    fun appLabel(context: Context, name: String, user: UserHandle): String =
        if (user == Process.myUserHandle()) name
        else context.getString(com.android.dialer.R.string.voip_clone_app, name)

    fun parse(context: Context, sbn: StatusBarNotification): VoipCall? {
        val appName = apps[sbn.packageName] ?: return null
        val user = UserHandle.getUserHandleForUid(sbn.uid)
        if (user != sbn.user) return null
        val isClone = user != Process.myUserHandle()
        if (!supportsUser(context, user)) return null
        val notification = sbn.notification
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val extras = notification.extras
        val answer = extras.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)
        val decline = extras.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
        val hangup = extras.getParcelable(Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)
        val appActions = notification.actions.orEmpty().filter {
            it.actionIntent != null && it.remoteInputs.isNullOrEmpty() && !it.title.isNullOrBlank()
        }.map { VoipAction(it.title.toString().take(100), it.actionIntent) }
        val state = VoipNotificationState.detect(notification, appActions.map { it.title },
            answer != null, decline != null, hangup != null) ?: return null
        val incoming = state == VoipNotificationState.INCOMING
        val ongoing = state == VoipNotificationState.ONGOING

        val actions = buildList {
            if (incoming && decline != null) add(VoipAction(context.getString(
                com.android.dialer.R.string.voip_decline), decline))
            if (incoming && answer != null) add(VoipAction(context.getString(
                com.android.dialer.R.string.voip_answer), answer))
            if (!incoming && hangup != null) add(VoipAction(context.getString(
                com.android.dialer.R.string.voip_hang_up), hangup))
            addAll(appActions)
        }.distinctBy { it.intent }.take(4)
        val caller = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
            ?.name?.toString()?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                ?.takeIf { it.isNotBlank() } ?: appName
        val contactUri = if (isClone) null else VoipContacts.notificationContact(context, sbn.packageName, notification)
        val previous = calls.value.firstOrNull {
            it.key == sbn.key && it.uid == sbn.uid && !(incoming && it.ongoing) &&
                !(it.contactUri?.startsWith("tel:") == true && contactUri?.startsWith("tel:") == true &&
                    it.contactUri != contactUri)
        }
        val avatar = extractPersonPhoto(context, sbn.packageName, notification) ?: previous?.avatar
        if (avatar != null) {
            com.android.dialer.expressive.CallerPhotoStore(context).saveVoipAvatar(caller, avatar)
        }
        return VoipCall(sbn.key, previous?.token ?: UUID.randomUUID().toString(),
            sbn.packageName, sbn.uid,
            appLabel(context, appName, user),
            caller.take(200), incoming,
            ongoing, previous?.date ?: sbn.postTime,
            sbn.postTime, actions,
            notification.contentIntent,
            if (previous?.contactUri?.startsWith("tel:") == true) previous.contactUri
            else contactUri ?: previous?.contactUri,
            avatar)
    }

    fun extractPersonPhoto(context: Context, packageName: String, notification: Notification): Bitmap? {
        val extras = notification.extras ?: return null

        fun loadFromIcon(icon: Icon?): Bitmap? {
            if (icon == null) return null
            return try {
                val pkgContext = try {
                    context.createPackageContext(packageName, Context.CONTEXT_RESTRICTED)
                } catch (_: Throwable) {
                    context
                }
                val drawable = icon.loadDrawable(pkgContext) ?: icon.loadDrawable(context) ?: return null
                if (drawable is BitmapDrawable && drawable.bitmap != null) {
                    return drawable.bitmap
                }
                val width = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 256
                val height = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 256
                val bitmap = Bitmap.createBitmap(width.coerceIn(1, 1024), height.coerceIn(1, 1024), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bitmap
            } catch (e: Throwable) {
                Log.w("VoipCalls", "Could not load icon drawable", e)
                null
            }
        }

        try {
            val person = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
            loadFromIcon(person?.icon)?.let { return it }
        } catch (_: Throwable) {}

        try {
            val people = extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java)
            people?.firstOrNull()?.icon?.let { icon ->
                loadFromIcon(icon)?.let { return it }
            }
        } catch (_: Throwable) {}

        try {
            notification.getLargeIcon()?.let { loadFromIcon(it) }?.let { return it }
        } catch (_: Throwable) {}

        try {
            val bmp = notification.largeIcon
            if (bmp != null) return bmp
        } catch (_: Throwable) {}

        try {
            val obj = extras.get(Notification.EXTRA_LARGE_ICON)
            if (obj is Icon) loadFromIcon(obj)?.let { return it }
            if (obj is Bitmap) return obj
        } catch (_: Throwable) {}

        try {
            val obj = extras.get(Notification.EXTRA_PICTURE)
            if (obj is Bitmap) return obj
            if (obj is Icon) loadFromIcon(obj)?.let { return it }
        } catch (_: Throwable) {}

        try {
            val obj = extras.get("android.largeIcon.big")
            if (obj is Icon) loadFromIcon(obj)?.let { return it }
            if (obj is Bitmap) return obj
        } catch (_: Throwable) {}

        try {
            val person = extras.getParcelable("android.messagingUser", Person::class.java)
            loadFromIcon(person?.icon)?.let { return it }
        } catch (_: Throwable) {}

        return null
    }
}
