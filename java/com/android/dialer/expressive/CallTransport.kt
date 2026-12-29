/*
 * Copyright (C) 2026 The PenguinOS Project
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

package com.android.dialer.expressive

import android.os.Bundle
import android.telephony.TelephonyManager
import androidx.annotation.StringRes
import com.android.dialer.R

internal object CallTransport {
    private const val EXTRA_CALL_NETWORK_TYPE = "android.telecom.extra.CALL_NETWORK_TYPE"

    @StringRes
    fun liveLabel(wifi: Boolean, extras: Bundle?): Int {
        val network = extras?.getInt(EXTRA_CALL_NETWORK_TYPE, TelephonyManager.NETWORK_TYPE_UNKNOWN)
            ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
        return when {
            wifi || network == TelephonyManager.NETWORK_TYPE_IWLAN -> R.string.expressive_call_transport_wifi
            network == TelephonyManager.NETWORK_TYPE_NR -> R.string.expressive_call_transport_nr
            network == TelephonyManager.NETWORK_TYPE_LTE -> R.string.expressive_call_transport_lte
            else -> 0
        }
    }
}
