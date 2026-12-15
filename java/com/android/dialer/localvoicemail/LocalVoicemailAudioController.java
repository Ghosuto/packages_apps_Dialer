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

package com.android.dialer.localvoicemail;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.telecom.PhoneAccountHandle;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.dialer.R;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sends audio to the call uplink and records only the call downlink. */
public final class LocalVoicemailAudioController {
  private static final String TAG = "LocalVoicemailAudio";
  static final int SAMPLE_RATE = 16000;
  static final int BYTES_PER_SECOND = SAMPLE_RATE * 2;
  static final int MAX_GREETING_SECONDS = 30;
  private static final long UPLINK_SETTLE_DELAY_MS = 500;
  private static final long UPLINK_UNMUTE_WAIT_MS = 500;
  private static final long POST_GREETING_MUTE_DELAY_MS = 100;
  private static final long ROUTE_CHECK_INTERVAL_MS = 250;
  private static final int TRAILING_SILENCE_BYTES = SAMPLE_RATE / 2;

  public interface AudioControllerCallback {
    void onGreetingStarted();
    void onGreetingFinished();
    void onRecordingStarted();
    void onRecordingCompleted(@Nullable File recordedFile, long durationSeconds);
    void onError(String message, Exception exception);
  }

  private final Context mContext;
  private final AudioManager mAudioManager;
  private final Handler mMainHandler = new Handler(Looper.getMainLooper());
  private final ExecutorService mWorker = Executors.newSingleThreadExecutor();
  private Session mSession;

  public LocalVoicemailAudioController(@NonNull Context context) {
    mContext = context.getApplicationContext();
    mAudioManager = mContext.getSystemService(AudioManager.class);
  }

  public static boolean isSupported(Context context) {
    return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        == PackageManager.PERMISSION_GRANTED && hasCallAudioSupport(context);
  }

  public static boolean hasCallAudioSupport(Context context) {
    UserManager users = context.getSystemService(UserManager.class);
    if (users != null && !users.isUserUnlocked()) return false;
    for (String permission : new String[] {
        Manifest.permission.CALL_AUDIO_INTERCEPTION,
        Manifest.permission.MODIFY_AUDIO_ROUTING}) {
      if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
    }
    AudioManager audio = context.getSystemService(AudioManager.class);
    try {
      return audio != null && audio.isPstnCallAudioInterceptable();
    } catch (RuntimeException exception) {
      Log.w(TAG, "Call audio interception is unavailable", exception);
      return false;
    }
  }

  public synchronized boolean isSessionBusy() {
    return mSession != null;
  }

  public synchronized void startVoicemailSession(
      @NonNull String callerNumber, int maxDurationSeconds,
      @Nullable PhoneAccountHandle account, @NonNull AudioControllerCallback callback) {
    if (mSession != null) throw new IllegalStateException("A voicemail session is still finishing");
    Session session = new Session(callerNumber, maxDurationSeconds, account, callback);
    mSession = session;
    mWorker.execute(() -> runSession(session));
  }

  /** Cancellation never joins an audio thread on the main thread. */
  public synchronized void stopSessionAndNotify() {
    if (mSession == null) return;
    Session session = mSession;
    session.stopped = true;
    synchronized (session) {
      if (session.track != null) {
        try {
          session.track.pause();
          session.track.flush();
        } catch (IllegalStateException ignored) { }
      }
    }
  }

  private void runSession(Session session) {
    File message = null;
    Exception failure = null;
    long duration = 0;
    try {
      if (mAudioManager == null) {
        throw new IOException("AudioManager is unavailable");
      }
      byte[] greeting = readGreeting();
      if (session.stopped) return;
      postGreetingStarted(session);
      waitForUplinkReady(session);
      if (session.stopped) return;
      Log.i(TAG, "Starting voicemail greeting: mode=" + mAudioManager.getMode()
          + " micMuted=" + mAudioManager.isMicrophoneMute()
          + " greetingBytes=" + greeting.length);
      playGreetingWithFallback(session, greeting);
      releaseTrack(session);
      if (session.stopped) return;
      postGreetingFinished(session);
      sleepInterruptibly(session, POST_GREETING_MUTE_DELAY_MS);
      if (session.stopped) return;
      AudioFormat input = new AudioFormat.Builder()
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SAMPLE_RATE)
          .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
      AudioRecord record = mAudioManager.getCallDownlinkExtractionAudioRecord(input);
      synchronized (session) { session.record = record; }
      if (session.stopped) return;
      if (record.getState() != AudioRecord.STATE_INITIALIZED) {
        throw new IOException("Unable to initialize call audio interception");
      }
      message = recordMessage(session);
      if (message != null) {
        duration = Math.max(1, (message.length() - 44) / BYTES_PER_SECOND);
        LocalVoicemailStore.stage(mContext, session.number, duration, session.account, message);
      }
    } catch (Exception exception) {
      failure = exception;
      Log.e(TAG, "Voicemail audio session failed", exception);
    } finally {
      releaseAudio(session);
      File completedMessage = message;
      long completedDuration = duration;
      Exception completedFailure = failure;
      mMainHandler.post(() -> {
        synchronized (LocalVoicemailAudioController.this) {
          if (mSession == session) mSession = null;
        }
        if (completedFailure != null && !session.stopped) {
          session.callback.onError("Unable to record local voicemail", completedFailure);
        } else {
          session.callback.onRecordingCompleted(completedMessage, completedDuration);
        }
      });
    }
  }

  private void waitForUplinkReady(Session session) throws InterruptedException {
    sleepInterruptibly(session, UPLINK_SETTLE_DELAY_MS);
    long unmuteDeadline = SystemClock.elapsedRealtime() + UPLINK_UNMUTE_WAIT_MS;
    while (!session.stopped && mAudioManager != null && mAudioManager.isMicrophoneMute()
        && SystemClock.elapsedRealtime() < unmuteDeadline) {
      Thread.sleep(25);
    }
  }

  private static void sleepInterruptibly(Session session, long durationMs)
      throws InterruptedException {
    long deadline = SystemClock.elapsedRealtime() + durationMs;
    while (!session.stopped) {
      long remaining = deadline - SystemClock.elapsedRealtime();
      if (remaining <= 0) return;
      Thread.sleep(Math.min(25, remaining));
    }
  }

  private byte[] readGreeting() throws IOException {
    String path = LocalVoicemailPreferences.getCustomGreetingPath(mContext);
    if (path != null && new File(path).isFile()) {
      try (InputStream input = new FileInputStream(path)) {
        int pauseFrames = SAMPLE_RATE / 6;
        int toneFrames = SAMPLE_RATE / 4;
        int fadeFrames = SAMPLE_RATE / 100;
        int extraBytes = (pauseFrames + toneFrames) * 2 + TRAILING_SILENCE_BYTES;
        byte[] greeting = readPcmDataFromWav(input, extraBytes);
        int pcmLength = greeting.length - extraBytes;
        int toneOffset = pcmLength + pauseFrames * 2;
        for (int frame = 0; frame < toneFrames; frame++) {
          double envelope = 1.0;
          if (frame < fadeFrames) envelope = (double) frame / fadeFrames;
          else if (frame >= toneFrames - fadeFrames) {
            envelope = (double) (toneFrames - frame) / fadeFrames;
          }
          short sample = (short) (Math.sin(frame * 2 * Math.PI * 880 / SAMPLE_RATE) * 10000 * envelope);
          greeting[toneOffset + frame * 2] = (byte) sample;
          greeting[toneOffset + frame * 2 + 1] = (byte) (sample >> 8);
        }
        return greeting;
      } catch (IOException exception) {
        Log.w(TAG, "Using the default voicemail greeting because the custom greeting could not be read",
            exception);
      }
    }
    try (InputStream input = mContext.getResources()
        .openRawResource(R.raw.local_voicemail_default_greeting_wav)) {
      return readPcmDataFromWav(input, TRAILING_SILENCE_BYTES);
    }
  }

  @Nullable
  private AudioDeviceInfo findTelephonyOutputDevice() {
    if (mAudioManager == null) return null;
    for (AudioDeviceInfo device : mAudioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
      if (device.getType() == AudioDeviceInfo.TYPE_TELEPHONY) {
        return device;
      }
    }
    return null;
  }

  private static boolean prefersStereo(@Nullable AudioDeviceInfo device) {
    if (device == null) return false;
    int[] counts = device.getChannelCounts();
    if (counts == null || counts.length == 0) return false;
    boolean hasMono = false;
    boolean hasStereo = false;
    for (int count : counts) {
      if (count == 1) hasMono = true;
      else if (count == 2) hasStereo = true;
    }
    return hasStereo && !hasMono;
  }

  private static byte[] convertMonoToStereo(byte[] monoPcm) {
    byte[] stereo = new byte[monoPcm.length * 2];
    for (int i = 0; i + 1 < monoPcm.length; i += 2) {
      byte lo = monoPcm[i];
      byte hi = monoPcm[i + 1];
      int out = i * 2;
      stereo[out] = lo;
      stereo[out + 1] = hi;
      stereo[out + 2] = lo;
      stereo[out + 3] = hi;
    }
    return stereo;
  }

  private void setIncallMusicEnabled(boolean enabled) {
    if (mAudioManager == null) return;
    try {
      mAudioManager.setParameters(
          enabled ? "incall_music_enabled=true" : "incall_music_enabled=false");
    } catch (RuntimeException exception) {
      Log.w(TAG, "Unable to set incall_music_enabled=" + enabled, exception);
    }
  }

  private AudioTrack createIncallMusicTrack(AudioDeviceInfo telephonyDevice, boolean stereo)
      throws IOException {
    int channelMask = stereo ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
    int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, channelMask,
        AudioFormat.ENCODING_PCM_16BIT);
    int bufferSize = Math.max(minBuffer * 2, 16384);
    AudioTrack track = new AudioTrack.Builder()
        .setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build())
        .setAudioFormat(new AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(channelMask)
            .build())
        .setBufferSizeInBytes(bufferSize)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build();
    if (track.getState() != AudioTrack.STATE_INITIALIZED) {
      track.release();
      throw new IOException("Unable to initialize incall music track (stereo=" + stereo + ")");
    }
    if (!track.setPreferredDevice(telephonyDevice)) {
      track.release();
      throw new IOException("Unable to select telephony uplink for incall music track");
    }
    return track;
  }

  private void playGreetingWithFallback(Session session, byte[] monoPcm)
      throws IOException, InterruptedException {
    AudioDeviceInfo telephonyDevice = findTelephonyOutputDevice();
    boolean preferStereo = prefersStereo(telephonyDevice);
    boolean[][] attempts = telephonyDevice != null
        ? new boolean[][] {
            {true, true},
            {false, preferStereo},
            {false, !preferStereo}
          }
        : new boolean[][] {
            {false, preferStereo},
            {false, !preferStereo}
          };
    setIncallMusicEnabled(true);
    try {
      AudioTrack routedTrack = null;
      boolean routedIncallMusic = false;
      boolean routedStereo = false;
      int silenceBytes = 0;
      Exception lastError = null;
      for (int i = 0; i < attempts.length; i++) {
        if (session.stopped) return;
        boolean incallMusic = attempts[i][0];
        boolean stereo = attempts[i][1];
        try {
          AudioTrack track;
          if (incallMusic) {
            track = createIncallMusicTrack(telephonyDevice, stereo);
          } else {
            AudioFormat output = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(stereo ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO)
                .build();
            track = mAudioManager.getCallUplinkInjectionAudioTrack(output);
          }
          synchronized (session) { session.track = track; }
          if (session.stopped) return;
          if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            throw new IOException("Unable to initialize voicemail uplink track (incallMusic="
                + incallMusic + ", stereo=" + stereo + ")");
          }
          if (!incallMusic && telephonyDevice != null) {
            track.setPreferredDevice(telephonyDevice);
          }
          silenceBytes = primeAndRouteToTelephony(session, track, incallMusic ? 400 : 1000, incallMusic);
          if (session.stopped) return;
          routedTrack = track;
          routedIncallMusic = incallMusic;
          routedStereo = stereo;
          break;
        } catch (IOException | RuntimeException exception) {
          lastError = exception;
          releaseTrack(session);
          if (session.stopped) return;
          if (i == attempts.length - 1) {
            if (exception instanceof IOException) throw (IOException) exception;
            throw new IOException("Voicemail greeting routing failed", exception);
          }
          Log.w(TAG, "Retrying voicemail greeting with fallback track (incallMusic="
              + incallMusic + ", stereo=" + stereo + ")", exception);
        }
      }
      if (routedTrack == null) {
        if (lastError instanceof IOException) throw (IOException) lastError;
        throw new IOException("Voicemail greeting routing failed", lastError);
      }
      byte[] pcm = routedStereo ? convertMonoToStereo(monoPcm) : monoPcm;
      streamGreeting(session, routedTrack, pcm, silenceBytes);
      Log.i(TAG, "Voicemail greeting playback completed (incallMusic=" + routedIncallMusic
          + ", stereo=" + routedStereo + ")");
    } finally {
      setIncallMusicEnabled(false);
    }
  }

  private static boolean isRoutedToTelephony(AudioTrack track) {
    AudioDeviceInfo device = track.getRoutedDevice();
    return device != null && device.getType() == AudioDeviceInfo.TYPE_TELEPHONY;
  }

  private int primeAndRouteToTelephony(
      Session session, AudioTrack track, long timeoutMs, boolean incallMusic)
      throws IOException, InterruptedException {
    int frameSize = Math.max(2, track.getChannelCount() * 2);
    int primeFrames = Math.min(track.getStartThresholdInFrames(), track.getBufferSizeInFrames());
    int silenceBytes = Math.max(frameSize, primeFrames * frameSize);
    int primedBytes;
    synchronized (session) {
      if (session.stopped) return 0;
      track.setVolume(1f);
      primedBytes = track.write(new byte[silenceBytes], 0, silenceBytes, AudioTrack.WRITE_NON_BLOCKING);
      if (primedBytes < 0) {
        throw new IOException("Unable to prime the voicemail greeting track: " + primedBytes);
      }
      track.play();
    }
    long routeDeadline = SystemClock.elapsedRealtime() + timeoutMs;
    while (!session.stopped && !isRoutedToTelephony(track)) {
      if (SystemClock.elapsedRealtime() >= routeDeadline) {
        AudioDeviceInfo routed = track.getRoutedDevice();
        throw new IOException("Voicemail greeting did not route to the telephony uplink (incallMusic="
            + incallMusic + ", routed=" + (routed != null ? routed.getType() : "null")
            + ", ch=" + track.getChannelCount() + ")");
      }
      Thread.sleep(10);
    }
    if (!session.stopped) {
      Log.i(TAG, "Voicemail greeting routed to telephony uplink (incallMusic=" + incallMusic
          + ", ch=" + track.getChannelCount()
          + ", sr=" + track.getSampleRate()
          + ", micMuted=" + mAudioManager.isMicrophoneMute() + ")");
    }
    return primedBytes;
  }

  private void streamGreeting(Session session, AudioTrack track, byte[] pcm, int silenceBytes)
      throws IOException, InterruptedException {
    int frameSize = Math.max(2, track.getChannelCount() * 2);
    int totalBytes = silenceBytes + pcm.length;
    int totalFrames = totalBytes / frameSize;
    int bytesPerSecond = SAMPLE_RATE * frameSize;
    long now = SystemClock.elapsedRealtime();
    long deadline = now + totalBytes * 1000L / bytesPerSecond + 5000;
    long nextRouteCheck = now + ROUTE_CHECK_INTERVAL_MS;
    int offset = 0;
    while (!session.stopped && offset < pcm.length) {
      now = SystemClock.elapsedRealtime();
      if (now >= deadline) throw new IOException("Greeting timed out");
      if (now >= nextRouteCheck) {
        requireTelephonyRoute(track);
        nextRouteCheck = now + ROUTE_CHECK_INTERVAL_MS;
      }
      int written = track.write(pcm, offset, Math.min(4096, pcm.length - offset),
          AudioTrack.WRITE_NON_BLOCKING);
      if (written < 0) throw new IOException("Greeting write failed: " + written);
      offset += written;
      if (written == 0) Thread.sleep(10);
    }
    while (!session.stopped && track.getPlaybackHeadPosition() < totalFrames) {
      now = SystemClock.elapsedRealtime();
      if (now >= deadline) throw new IOException("Greeting did not finish");
      if (now >= nextRouteCheck) {
        requireTelephonyRoute(track);
        nextRouteCheck = now + ROUTE_CHECK_INTERVAL_MS;
      }
      Thread.sleep(10);
    }
    synchronized (session) {
      if (!session.stopped) {
        requireTelephonyRoute(track);
        track.stop();
      }
    }
  }

  private static void requireTelephonyRoute(AudioTrack track) throws IOException {
    if (!isRoutedToTelephony(track)) {
      throw new IOException("Voicemail greeting lost the telephony uplink");
    }
  }

  @Nullable
  private File recordMessage(Session session) throws IOException, InterruptedException {
    File file = File.createTempFile("local_voicemail_", ".wav", mContext.getFilesDir());
    boolean valid = false;
    long bytes = 0;
    boolean hasAudio = false;
    try (RandomAccessFile output = new RandomAccessFile(file, "rw")) {
      writeWavHeader(output, 0);
      synchronized (session) {
        if (session.stopped) return null;
        session.record.startRecording();
      }
      if (session.record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
        throw new IOException("Call capture did not start");
      }
      postRecordingStarted(session);
      long maxBytes = (long) session.maxDuration * BYTES_PER_SECOND;
      long deadline = SystemClock.elapsedRealtime() + session.maxDuration * 1000L;
      byte[] buffer = new byte[2048];
      while (!session.stopped && bytes < maxBytes && SystemClock.elapsedRealtime() < deadline) {
        int size = (int) Math.min(buffer.length, maxBytes - bytes);
        int read;
        try {
          read = session.record.read(buffer, 0, size, AudioRecord.READ_NON_BLOCKING);
        } catch (IllegalStateException exception) {
          if (bytes > 0 || session.stopped) break;
          throw exception;
        }
        if (read < 0) {
          if (bytes == 0 && !session.stopped) throw new IOException("Call capture read failed: " + read);
          break;
        }
        if (read == 0) {
          Thread.sleep(10);
          continue;
        }
        if ((read & 1) != 0) throw new IOException("Incomplete PCM frame from call capture");
        output.write(buffer, 0, read);
        bytes += read;
        for (int i = 0; i < read && !hasAudio; i++) hasAudio = buffer[i] != 0;
      }
      writeWavHeader(output, bytes);
      output.getFD().sync();
      valid = bytes > 0 && hasAudio;
      return valid ? file : null;
    } finally {
      if (!valid) file.delete();
    }
  }

  private void postGreetingStarted(Session session) {
    postIfActive(session, () -> session.callback.onGreetingStarted());
  }

  private void postGreetingFinished(Session session) {
    postIfActive(session, () -> session.callback.onGreetingFinished());
  }

  private void postRecordingStarted(Session session) {
    postIfActive(session, () -> session.callback.onRecordingStarted());
  }

  private void postIfActive(Session session, Runnable action) {
    mMainHandler.post(() -> {
      synchronized (LocalVoicemailAudioController.this) {
        if (mSession != session || session.stopped) return;
      }
      action.run();
    });
  }

  private static void releaseTrack(Session session) {
    synchronized (session) {
      if (session.track != null) {
        try { session.track.stop(); } catch (IllegalStateException ignored) { }
        try { session.track.release(); } catch (RuntimeException ignored) { }
        session.track = null;
      }
    }
  }

  private static void releaseAudio(Session session) {
    synchronized (session) {
      if (session.record != null) {
        try { session.record.stop(); } catch (IllegalStateException ignored) { }
        try { session.record.release(); } catch (RuntimeException ignored) { }
        session.record = null;
      }
    }
    releaseTrack(session);
  }

  /** Reads RIFF chunks instead of searching for a "data" byte sequence inside arbitrary audio. */
  static byte[] readPcmDataFromWav(InputStream input) throws IOException {
    return readPcmDataFromWav(input, 0);
  }

  private static byte[] readPcmDataFromWav(InputStream input, int trailingZeroBytes)
      throws IOException {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int read;
    int limit = MAX_GREETING_SECONDS * BYTES_PER_SECOND + 65536;
    while ((read = input.read(buffer)) != -1) {
      if (output.size() + read > limit) throw new IOException("Greeting is too large");
      output.write(buffer, 0, read);
    }
    byte[] wav = output.toByteArray();
    if (wav.length < 12 || !chunkEquals(wav, 0, "RIFF") || !chunkEquals(wav, 8, "WAVE")) {
      throw new IOException("Greeting must be a PCM WAV file");
    }
    boolean supportedFormat = false;
    for (int offset = 12; offset <= wav.length - 8; ) {
      long length = unsignedInt(wav, offset + 4);
      int start = offset + 8;
      if (length > wav.length - start) throw new IOException("Truncated WAV chunk");
      if (chunkEquals(wav, offset, "fmt ")) {
        supportedFormat = length >= 16 && unsignedShort(wav, start) == 1
            && unsignedShort(wav, start + 2) == 1
            && unsignedInt(wav, start + 4) == SAMPLE_RATE
            && unsignedShort(wav, start + 12) == 2 && unsignedShort(wav, start + 14) == 16;
      } else if (chunkEquals(wav, offset, "data")) {
        if (!supportedFormat || length == 0 || (length & 1) != 0
            || length > MAX_GREETING_SECONDS * BYTES_PER_SECOND) {
          throw new IOException("Greeting must be 16 kHz mono PCM16 and at most 30 seconds");
        }
        byte[] pcm = new byte[(int) length + trailingZeroBytes];
        System.arraycopy(wav, start, pcm, 0, (int) length);
        return pcm;
      }
      offset = start + (int) length + ((int) length & 1);
    }
    throw new IOException("Greeting contains no PCM data");
  }

  private static boolean chunkEquals(byte[] data, int offset, String chunk) {
    for (int i = 0; i < 4; i++) if (data[offset + i] != chunk.charAt(i)) return false;
    return true;
  }

  private static int unsignedShort(byte[] data, int offset) {
    return (data[offset] & 255) | ((data[offset + 1] & 255) << 8);
  }

  private static long unsignedInt(byte[] data, int offset) {
    return (unsignedShort(data, offset) | ((long) unsignedShort(data, offset + 2) << 16));
  }

  static void writeWavHeader(RandomAccessFile output, long length) throws IOException {
    output.seek(0);
    output.writeBytes("RIFF");
    writeLittleEndian(output, length + 36, 4);
    output.writeBytes("WAVEfmt ");
    writeLittleEndian(output, 16, 4);
    writeLittleEndian(output, 1, 2);
    writeLittleEndian(output, 1, 2);
    writeLittleEndian(output, SAMPLE_RATE, 4);
    writeLittleEndian(output, BYTES_PER_SECOND, 4);
    writeLittleEndian(output, 2, 2);
    writeLittleEndian(output, 16, 2);
    output.writeBytes("data");
    writeLittleEndian(output, length, 4);
  }

  private static void writeLittleEndian(RandomAccessFile output, long value, int bytes)
      throws IOException {
    for (int i = 0; i < bytes; i++) output.write((int) (value >> (i * 8)) & 255);
  }

  private static final class Session {
    final String number;
    final int maxDuration;
    final PhoneAccountHandle account;
    final AudioControllerCallback callback;
    volatile boolean stopped;
    AudioTrack track;
    AudioRecord record;

    Session(String number, int maxDuration, PhoneAccountHandle account,
        AudioControllerCallback callback) {
      this.number = number;
      this.maxDuration = Math.max(1, Math.min(120, maxDuration));
      this.account = account;
      this.callback = callback;
    }
  }
}
