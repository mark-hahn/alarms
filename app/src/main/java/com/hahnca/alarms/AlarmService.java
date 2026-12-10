package com.hahnca.alarms;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Started by the system alarm (see {@link Alarm#store}): rings the due alarms and brings up
 * MainActivity. Uses a quiet deferred foreground notification (no heads-up banner, no Snooze/Stop
 * actions) whenever MainActivity is already open or can be launched directly over other apps; only
 * uses a full-screen intent notification when locked or asleep so Android wakes the screen.
 */
public class AlarmService extends Service {
  static final String STOP = "stop";
  static final int SNOOZE_MIN = 10;
  private static final String CHANNEL_LOCK = "alarm";
  private static final String CHANNEL_QUIET = "alarm_quiet";
  private static final long OVERLAY_SETTLE_MS = 300;
  private static final long OVERLAY_KEEP_MS = 3000;

  /** Ids of the alarms sounding now. Main thread only; MainActivity reads it (same process). */
  static final Set<Integer> sounding = new HashSet<>();
  private static AlarmService running;

  static boolean isRinging() {
    return !sounding.isEmpty();
  }

  /** Once MainActivity is visible, drop any full-screen notification down to the silent channel. */
  static void onActivityShown() {
    if (running == null) return;
    running.removeOverlay();
    if (running.usedFullScreen) {
      running.usedFullScreen = false;
      running.startForeground(1, running.notification(running.lastTitle, false),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
    }
  }

  private final Handler handler = new Handler(Looper.getMainLooper());
  private Ringtone ringtone;
  private View overlay;
  private String lastTitle = "Alarm";
  private boolean usedFullScreen;

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent == null ? null : intent.getAction();
    if (STOP.equals(action)) {
      if (running == this) running = null;
      handler.removeCallbacksAndMessages(null);
      removeOverlay();
      silence();
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf();
      return START_NOT_STICKY;
    }

    List<Alarm> due = Alarm.takeDue(this);
    boolean stale = due.isEmpty() && !isRinging();
    List<String> names = new ArrayList<>();
    for (Alarm a : due) if (!a.name.isEmpty()) names.add(a.name);
    String title = names.isEmpty() ? "Alarm" : String.join(", ", names);
    boolean unlocked = getSystemService(PowerManager.class).isInteractive()
        && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    boolean needFullScreen = !stale && MainActivity.current == null
        && !(unlocked && Settings.canDrawOverlays(this));
    // startForeground first, whatever happens: a service started by startForegroundService must call it.
    startForeground(1, notification(title, needFullScreen),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
    if (stale) {  // stale: the alarm was deleted or moved after being armed
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf();
      return START_NOT_STICKY;
    }
    running = this;
    lastTitle = title;
    usedFullScreen = needFullScreen;
    for (Alarm a : due) sounding.add(a.id);
    if (MainActivity.current != null) MainActivity.current.onAlarmChanged();
    else if (!needFullScreen) openOverOtherApps();
    play();
    return START_NOT_STICKY;
  }

  private Notification notification(String title, boolean fullScreen) {
    NotificationManager nm = getSystemService(NotificationManager.class);
    String id = fullScreen ? CHANNEL_LOCK : CHANNEL_QUIET;
    NotificationChannel ch = new NotificationChannel(id, fullScreen ? "Alarm (lock screen)" : "Alarm",
        fullScreen ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_LOW);
    ch.setSound(null, null);  // the ringtone is the sound
    ch.enableVibration(false);
    nm.createNotificationChannel(ch);
    PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
        PendingIntent.FLAG_IMMUTABLE);
    Notification.Builder b = new Notification.Builder(this, id)
        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
        .setContentTitle(title)
        .setOngoing(true)
        .setContentIntent(open);
    if (fullScreen) {
      // Wakes the screen and opens MainActivity over the lock screen; never used while unlocked
      // (where Android would drop down a heads-up banner instead).
      b.setCategory(Notification.CATEGORY_ALARM).setFullScreenIntent(open, true);
    } else {
      // Silent foreground-service notification: never drops down a banner, deferred ~10 s.
      b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED);
    }
    return b.build();
  }

  /**
   * With the phone unlocked and in use, opens MainActivity over whatever app is showing. Starting an
   * activity from the background needs "Display over other apps" (granted by ./deploy) and, since
   * Android 15, a visible overlay window, so a 1-pixel one is shown around the launch.
   */
  private void openOverOtherApps() {
    if (!Settings.canDrawOverlays(this)) return;
    removeOverlay();
    overlay = new View(this);
    getSystemService(WindowManager.class).addView(overlay, new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT));
    handler.postDelayed(() -> startActivity(new Intent(this, MainActivity.class)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)), OVERLAY_SETTLE_MS);
    handler.postDelayed(this::removeOverlay, OVERLAY_KEEP_MS);
  }

  private void removeOverlay() {
    if (overlay != null) getSystemService(WindowManager.class).removeView(overlay);
    overlay = null;
  }

  private void play() {
    if (ringtone != null) ringtone.stop();
    // getRingtone can return null (no default alarm sound set); a crash here would mean a silent alarm.
    ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM));
    if (ringtone == null) ringtone = RingtoneManager.getRingtone(this, Settings.System.DEFAULT_RINGTONE_URI);
    if (ringtone == null) return;
    ringtone.setAudioAttributes(new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build());
    ringtone.setLooping(true);
    ringtone.play();
  }

  private void silence() {
    if (ringtone != null) ringtone.stop();
    ringtone = null;
    sounding.clear();
  }

  @Override
  public void onDestroy() {
    if (running == this) running = null;
    handler.removeCallbacksAndMessages(null);
    removeOverlay();
    silence();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
