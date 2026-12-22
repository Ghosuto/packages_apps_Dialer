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

import android.content.Context
import com.android.dialer.localvoicemail.LocalVoicemailManager
import com.android.incallui.call.CallList
import com.android.incallui.call.DialerCall
import com.android.incallui.call.state.DialerCallState

class CallbackReminderCallObserver private constructor(private val context: Context) : CallList.Listener {
    private val connectedCallIds = mutableSetOf<String>()

    override fun onCallListChange(callList: CallList) {
        for (call in callList.allCalls) {
            if (call.state != DialerCallState.ACTIVE ||
                LocalVoicemailManager.getInstance()?.isVoicemailActiveForCall(call) == true) continue
            if (connectedCallIds.add(call.id)) {
                call.number?.let { CallbackReminders.cancelForNumber(context, it) }
            }
        }
    }

    override fun onDisconnect(call: DialerCall) {
        connectedCallIds.remove(call.id)
    }

    override fun onIncomingCall(call: DialerCall) {}
    override fun onUpgradeToVideo(call: DialerCall) {}
    override fun onSessionModificationStateChange(call: DialerCall) {}
    override fun onWiFiToLteHandover(call: DialerCall) {}
    override fun onHandoverToWifiFailed(call: DialerCall) {}
    override fun onInternationalCallOnWifi(call: DialerCall) {}

    companion object {
        private var instance: CallbackReminderCallObserver? = null

        @JvmStatic
        fun init(context: Context) {
            if (instance != null) return
            val observer = CallbackReminderCallObserver(context.applicationContext)
            instance = observer
            CallList.getInstance().addListener(observer)
            LocalVoicemailManager.getInstance()?.addListener { observer.onCallListChange(CallList.getInstance()) }
        }
    }
}
