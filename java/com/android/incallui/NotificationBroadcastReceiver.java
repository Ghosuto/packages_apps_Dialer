/*
 * Copyright (C) 2015 The Android Open Source Project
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

package com.android.incallui;

import android.annotation.SuppressLint;
import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.telecom.CallAudioState;
import android.telecom.VideoProfile;

import androidx.annotation.NonNull;

import com.android.dialer.common.LogUtil;
import com.android.dialer.common.concurrent.DialerExecutorComponent;
import com.android.incallui.audiomode.AudioModeProvider;
import com.android.incallui.call.CallList;
import com.android.incallui.call.CallRecorder;
import com.android.incallui.call.DialerCall;
import com.android.incallui.call.TelecomAdapter;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;

/**
 * Accepts broadcast Intents which will be prepared by {@link StatusBarNotifier} and thus sent from
 * the notification manager. This should be visible from outside, but shouldn't be exported.
 */
public class NotificationBroadcastReceiver extends BroadcastReceiver {

  /**
   * Intent Action used for hanging up the current call from Notification bar. This will choose
   * first ringing call, first active call, or first background call (typically in STATE_HOLDING
   * state).
   */
  public static final String ACTION_DECLINE_INCOMING_CALL =
      "com.android.incallui.ACTION_DECLINE_INCOMING_CALL";

  public static final String ACTION_HANG_UP_ONGOING_CALL =
      "com.android.incallui.ACTION_HANG_UP_ONGOING_CALL";
  public static final String ACTION_MUTE_ONGOING_CALL =
      "com.android.incallui.ACTION_MUTE_ONGOING_CALL";
  public static final String ACTION_UNMUTE_ONGOING_CALL =
      "com.android.incallui.ACTION_UNMUTE_ONGOING_CALL";
  public static final String ACTION_ANSWER_VIDEO_INCOMING_CALL =
      "com.android.incallui.ACTION_ANSWER_VIDEO_INCOMING_CALL";
  public static final String ACTION_ANSWER_VOICE_INCOMING_CALL =
      "com.android.incallui.ACTION_ANSWER_VOICE_INCOMING_CALL";
  public static final String ACTION_ACCEPT_VIDEO_UPGRADE_REQUEST =
      "com.android.incallui.ACTION_ACCEPT_VIDEO_UPGRADE_REQUEST";
  public static final String ACTION_DECLINE_VIDEO_UPGRADE_REQUEST =
      "com.android.incallui.ACTION_DECLINE_VIDEO_UPGRADE_REQUEST";
  public static final String ACTION_TURN_ON_SPEAKER = "com.android.incallui.ACTION_TURN_ON_SPEAKER";
  public static final String ACTION_TURN_OFF_SPEAKER =
      "com.android.incallui.ACTION_TURN_OFF_SPEAKER";
  public static final String ACTION_TOGGLE_SPEAKER = "com.android.incallui.ACTION_TOGGLE_SPEAKER";
  public static final String ACTION_TOGGLE_CALL_RECORDING =
      "com.android.incallui.ACTION_TOGGLE_CALL_RECORDING";

  public static final String ACTION_PULL_EXTERNAL_CALL =
      "com.android.incallui.ACTION_PULL_EXTERNAL_CALL";

  public static final String ACTION_SEND_TO_LOCAL_VOICEMAIL =
      "com.android.incallui.ACTION_SEND_TO_LOCAL_VOICEMAIL";

  public static final String ACTION_PICK_UP_LOCAL_VOICEMAIL =
      "com.android.incallui.ACTION_PICK_UP_LOCAL_VOICEMAIL";

  public static final String EXTRA_NOTIFICATION_ID =
      "com.android.incallui.extra.EXTRA_NOTIFICATION_ID";

  public static final String EXTRA_CALL_ID =
      "com.android.incallui.extra.EXTRA_CALL_ID";

  @SuppressLint("MissingPermission")
  @Override
  public void onReceive(Context context, Intent intent) {
    final String action = intent.getAction();
    LogUtil.i("NotificationBroadcastReceiver.onReceive", "Broadcast from Notification: " + action);

    // TODO: Commands of this nature should exist in the CallList.
    if (action.equals(ACTION_ANSWER_VIDEO_INCOMING_CALL)) {
      answerIncomingCall(VideoProfile.STATE_BIDIRECTIONAL, context);
    } else if (action.equals(ACTION_ANSWER_VOICE_INCOMING_CALL)) {
      answerIncomingCall(VideoProfile.STATE_AUDIO_ONLY, context);
    } else if (action.equals(ACTION_DECLINE_INCOMING_CALL)) {
      declineIncomingCall();
    } else if (action.equals(ACTION_HANG_UP_ONGOING_CALL)) {
      hangUpOngoingCall();
    } else if (action.equals(ACTION_MUTE_ONGOING_CALL)) {
      TelecomAdapter.getInstance().mute(true);
    } else if (action.equals(ACTION_UNMUTE_ONGOING_CALL)) {
      TelecomAdapter.getInstance().mute(false);
    } else if (action.equals(ACTION_ACCEPT_VIDEO_UPGRADE_REQUEST)) {
      acceptUpgradeRequest(context);
    } else if (action.equals(ACTION_DECLINE_VIDEO_UPGRADE_REQUEST)) {
      declineUpgradeRequest();
    } else if (action.equals(ACTION_PULL_EXTERNAL_CALL)) {
      closeSystemDialogs(context);
      int notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1);
      InCallPresenter.getInstance().getExternalCallNotifier().pullExternalCall(notificationId);
    } else if (action.equals(ACTION_TURN_ON_SPEAKER)) {
      TelecomAdapter.getInstance().setAudioRoute(CallAudioState.ROUTE_SPEAKER);
    } else if (action.equals(ACTION_TURN_OFF_SPEAKER)) {
      TelecomAdapter.getInstance().setAudioRoute(CallAudioState.ROUTE_WIRED_OR_EARPIECE);
    } else if (action.equals(ACTION_TOGGLE_SPEAKER)) {
      toggleSpeaker();
    } else if (action.equals(ACTION_TOGGLE_CALL_RECORDING)) {
      toggleCallRecording(context);
    } else if (action.equals(ACTION_SEND_TO_LOCAL_VOICEMAIL)) {
      sendToLocalVoicemail(intent.getStringExtra(EXTRA_CALL_ID));
    } else if (action.equals(ACTION_PICK_UP_LOCAL_VOICEMAIL)) {
      DialerCall call = CallList.getInstance().getCallById(intent.getStringExtra(EXTRA_CALL_ID));
      com.android.dialer.localvoicemail.LocalVoicemailManager manager =
          com.android.dialer.localvoicemail.LocalVoicemailManager.getInstance();
      if (call != null && manager != null) manager.cancelVoicemailAndPickup(call);
    }
  }

  private void toggleSpeaker() {
    CallAudioState audioState = AudioModeProvider.getInstance().getAudioState();
    if (audioState != null && audioState.getRoute() == CallAudioState.ROUTE_SPEAKER) {
      int targetRoute =
          (audioState.getSupportedRouteMask() & CallAudioState.ROUTE_BLUETOOTH) != 0
              ? CallAudioState.ROUTE_BLUETOOTH
              : CallAudioState.ROUTE_WIRED_OR_EARPIECE;
      TelecomAdapter.getInstance().setAudioRoute(targetRoute);
    } else {
      TelecomAdapter.getInstance().setAudioRoute(CallAudioState.ROUTE_SPEAKER);
    }
  }

  private void toggleCallRecording(@NonNull Context context) {
    CallRecorder recorder = CallRecorder.getInstance();
    if (recorder.isRecording()) {
      recorder.finishRecording();
      return;
    }
    CallList callList = InCallPresenter.getInstance().getCallList();
    DialerCall activeCall = callList != null ? callList.getActiveCall() : null;
    if (activeCall == null || activeCall.isVideoCall() || !recorder.isEnabled()) {
      return;
    }
    for (String permission : CallRecorder.REQUIRED_PERMISSIONS) {
      if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
        InCallPresenter.getInstance().showInCall(false, false);
        return;
      }
    }
    recorder.startRecording(activeCall.getNumber(), activeCall.getCreationTimeMillis());
  }

  private void sendToLocalVoicemail(String callId) {
    CallList callList = InCallPresenter.getInstance().getCallList();
    if (callList == null) {
      LogUtil.e("NotificationBroadcastReceiver.sendToLocalVoicemail", "call list is null");
      return;
    }
    DialerCall call = callId == null ? null : callList.getCallById(callId);
    if (call != null) {
      com.android.dialer.localvoicemail.LocalVoicemailManager manager =
          com.android.dialer.localvoicemail.LocalVoicemailManager.getInstance();
      if (manager != null) {
        manager.sendToVoicemail(call);
      }
    }
  }

  private void acceptUpgradeRequest(Context context) {
    CallList callList = InCallPresenter.getInstance().getCallList();
    if (callList == null) {
      StatusBarNotifier.clearAllCallNotifications();
      LogUtil.e("NotificationBroadcastReceiver.acceptUpgradeRequest", "call list is empty");
    } else {
      DialerCall call = callList.getVideoUpgradeRequestCall();
      if (call != null) {
        call.getVideoTech().acceptVideoRequest(context);
      }
    }
  }

  private void declineUpgradeRequest() {
    CallList callList = InCallPresenter.getInstance().getCallList();
    if (callList == null) {
      StatusBarNotifier.clearAllCallNotifications();
      LogUtil.e("NotificationBroadcastReceiver.declineUpgradeRequest", "call list is empty");
    } else {
      DialerCall call = callList.getVideoUpgradeRequestCall();
      if (call != null) {
        call.getVideoTech().declineVideoRequest();
      }
    }
  }

  private void hangUpOngoingCall() {
    CallList callList = InCallPresenter.getInstance().getCallList();
    if (callList == null) {
      StatusBarNotifier.clearAllCallNotifications();
      LogUtil.e("NotificationBroadcastReceiver.hangUpOngoingCall", "call list is empty");
    } else {
      DialerCall call = callList.getOutgoingCall();
      if (call == null) {
        call = callList.getActiveOrBackgroundCall();
      }
      LogUtil.i(
          "NotificationBroadcastReceiver.hangUpOngoingCall", "disconnecting call, call: " + call);
      if (call != null) {
        call.disconnect();
      }
    }
  }

  private void answerIncomingCall(int videoState, @NonNull Context context) {
    CallList callList = InCallPresenter.getInstance().getCallList();
    if (callList == null) {
      StatusBarNotifier.clearAllCallNotifications();
      LogUtil.e("NotificationBroadcastReceiver.answerIncomingCall", "call list is empty");
    } else {
      DialerCall call = callList.getIncomingCall();
      if (call != null) {
        com.android.dialer.localvoicemail.LocalVoicemailManager voicemail =
            com.android.dialer.localvoicemail.LocalVoicemailManager.getInstance();
        if (voicemail != null) voicemail.onUserAnswer(call);
        Futures.addCallback(
            Futures.immediateFuture(null),
            new FutureCallback<Void>() {
              @Override
              public void onSuccess(Void result) {
                answerIncomingCallCallback(call, videoState);
              }

              @Override
              public void onFailure(Throwable t) {
                answerIncomingCallCallback(call, videoState);
                // TODO(erfanian): Enumerate all error states and specify recovery strategies.
                throw new RuntimeException("Failed to successfully complete pre call tasks.", t);
              }
            },
            DialerExecutorComponent.get(context).uiExecutor());
      }
    }
  }

  private void answerIncomingCallCallback(@NonNull DialerCall call, int videoState) {
    call.answer(videoState);
    InCallPresenter.getInstance().showInCall(false /* showDialpad */, false /* newOutgoingCall */);
  }

  private void declineIncomingCall() {
    CallList callList = InCallPresenter.getInstance().getCallList();
    if (callList == null) {
      StatusBarNotifier.clearAllCallNotifications();
      LogUtil.e("NotificationBroadcastReceiver.declineIncomingCall", "call list is empty");
    } else {
      DialerCall call = callList.getIncomingCall();
      if (call != null) {
        call.reject(false /* rejectWithMessage */, null);
      }
    }
  }

  /** Closes open system dialogs and the notification shade. */
  private void closeSystemDialogs(Context context) {
    final Intent intent = new Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
    final Bundle options = BroadcastOptions.makeBasic()
            .setDeliveryGroupPolicy(BroadcastOptions.DELIVERY_GROUP_POLICY_MOST_RECENT)
            .setDeferralPolicy(BroadcastOptions.DEFERRAL_POLICY_UNTIL_ACTIVE)
            .toBundle();
    context.sendBroadcast(intent, null /* receiverPermission */, options);
  }
}
