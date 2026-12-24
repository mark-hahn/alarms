package com.hahnca.alarms;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Two screens (layout main.xml). While an alarm rings or is snoozed (locked or unlocked): the
 * snooze/stop screen — four equal 25% rows (clock, alarm name, snooze countdown, SNOOZE / STOP).
 * While ringing, tapping anywhere outside STOP snoozes; while snoozing, SNOOZE adds 10 min,
 * STOP ends the snooze and closes the app, and Back / Home / screen-off close the screen while
 * keeping the snooze running. Otherwise (unlocked): the alarm list (tap a line to edit it), +, and
 * the next alarm.
 *
 * The manifest lets it draw over the lock screen so a ringing alarm can take over the phone, but it
 * must never stay there otherwise: it closes once stopped, when it is stopped (screen off or Home
 * stops it), and when it finds itself over a locked phone with nothing ringing or snoozed.
 */
public class MainActivity extends Activity {
  private static final float OFF_ROW_ALPHA = 0.3f;
  private static final int AMBER = 0xFFFFD54F;
  private static final int SKIP_RED = 0xFFFF5252;
  private static final int DAY_ON = Color.WHITE;
  private static final int DAY_OFF = 0xFF616161;
  private static final String NEXT_PREFIX = "Next Alarm:";

  /** Resumed instance, main thread only (same process as AlarmService). */
  static MainActivity current;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Runnable tick = this::onTick;
  private KeyguardManager keyguard;
  private boolean wasAlert;
  private View alert;
  private View home;
  private TextView alertName;
  private TextView countdown;
  private TextView nextTitle;
  private TextView next;
  private LinearLayout list;
  private EditDialog dialog;
  private long nextSkipEnd;  // earliest end of a skip shown red in the list (0 = none); then rebuild it

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    setContentView(R.layout.main);
    keyguard = getSystemService(KeyguardManager.class);
    alert = findViewById(R.id.alert);
    home = findViewById(R.id.home);
    alertName = findViewById(R.id.alertName);
    countdown = findViewById(R.id.countdown);
    nextTitle = findViewById(R.id.nextTitle);
    next = findViewById(R.id.next);
    list = findViewById(R.id.list);

    // While ringing, tapping anywhere outside STOP snoozes; while snoozing, only SNOOZE adds time.
    alert.setOnClickListener(v -> {
      if (AlarmService.isRinging()) snooze();
    });
    findViewById(R.id.snooze).setOnClickListener(v -> snooze());
    findViewById(R.id.stop).setOnClickListener(v -> stop());
    findViewById(R.id.add).setOnClickListener(v -> {
      Alarm a = Alarm.add(this);
      fillList();
      edit(a);
    });
    Alarm.restore(this);
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    if (Intent.ACTION_MAIN.equals(intent.getAction())) wasAlert = false;
  }

  @Override
  protected void onResume() {
    super.onResume();
    current = this;
    AlarmService.onActivityShown();
    fillList();
    onTick();
  }

  @Override
  protected void onPause() {
    if (current == this) current = null;
    handler.removeCallbacks(tick);
    super.onPause();
  }

  void onAlarmChanged() {
    onTick();
  }

  /**
   * Turning the screen off (or pressing Home / leaving the app) stops the activity; unless an alarm
   * is ringing it must not survive that. During a snooze the snooze keeps running and reopening the
   * app shows the snooze/stop screen again, while turning the screen back on shows the lock screen.
   */
  @Override
  protected void onStop() {
    if (!AlarmService.isRinging() && !isChangingConfigurations()) finish();
    super.onStop();
  }

  @Override
  protected void onDestroy() {
    if (dialog != null) dialog.dismiss();
    super.onDestroy();
  }

  /** Snoozes the ringing alarm, or adds another SNOOZE_MIN to the snooze when already snoozing. */
  private void snooze() {
    long until = System.currentTimeMillis() + AlarmService.SNOOZE_MIN * 60_000L;
    if (AlarmService.isRinging()) {
      Alarm.snooze(this, AlarmService.sounding, until);
      AlarmService.sounding.clear();
      startService(new Intent(this, AlarmService.class).setAction(AlarmService.STOP));
      onTick();
      return;
    }
    Alarm s = Alarm.snoozed(this);
    if (s != null) {
      Alarm.snooze(this, Collections.singleton(s.id), s.at + AlarmService.SNOOZE_MIN * 60_000L);
      onTick();
    }
  }

  /** Stops the ringing alarm or ends the current snooze, and closes the app. */
  private void stop() {
    if (AlarmService.isRinging()) {
      AlarmService.sounding.clear();
      startService(new Intent(this, AlarmService.class).setAction(AlarmService.STOP));
      finish();
      return;
    }
    if (Alarm.snoozed(this) != null) {
      Alarm.unsnooze(this);
      finish();
    }
  }

  private void edit(Alarm a) {
    if (dialog != null) dialog.dismiss();
    dialog = new EditDialog(this, a, this::fillList);
    dialog.show();
  }

  /**
   * Two lines per alarm. First: name, then time (grey when no day is ticked, i.e. it never rings).
   * Second: the seven weekdays, the alarm's days bright and the others dim. A whole row is greyed
   * out when the alarm is Off; while it skips its next ring (the dialog's Skip Next) all its text is red,
   * with a third line "Skipping next.".
   */
  private void fillList() {
    list.removeAllViews();
    nextSkipEnd = 0;
    List<Alarm> alarms = Alarm.load(this);
    if (alarms.isEmpty()) {
      TextView hint = text("No alarms. Tap + to add one.", 26, Color.GRAY);
      hint.setPadding(dp(8), dp(24), dp(8), dp(24));
      list.addView(hint);
      return;
    }
    for (Alarm a : alarms) {
      LinearLayout row = new LinearLayout(this);
      row.setOrientation(LinearLayout.VERTICAL);
      row.setPadding(dp(12), dp(12), dp(12), dp(12));
      if (!a.enabled) row.setAlpha(OFF_ROW_ALPHA);
      boolean skipping = a.isSkipping();
      if (skipping && (nextSkipEnd == 0 || a.skipUntil < nextSkipEnd)) nextSkipEnd = a.skipUntil;
      LinearLayout top = new LinearLayout(this);
      top.setGravity(Gravity.CENTER_VERTICAL);
      TextView label = text(a.name, 30, skipping ? SKIP_RED : Color.WHITE);
      label.setSingleLine(true);
      label.setEllipsize(TextUtils.TruncateAt.END);
      top.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
      TextView time = text(AlarmMath.hhmm(a.h, a.m), 42,
          skipping ? SKIP_RED : a.days == 0 ? Color.GRAY : AMBER);
      time.setPadding(dp(12), 0, 0, 0);
      top.addView(time);
      row.addView(top);
      row.addView(daysLine(a.days, skipping ? SKIP_RED : DAY_ON));
      if (skipping) row.addView(text("Skipping next.", 26, SKIP_RED));
      row.setOnClickListener(v -> edit(a));
      list.addView(row);
      View rule = new View(this);
      rule.setBackgroundColor(0xFF333333);
      list.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
    }
  }

  private TextView daysLine(int days, int onColor) {
    SpannableStringBuilder sb = new SpannableStringBuilder();
    for (int dow : AlarmMath.dayOrder()) {
      if (sb.length() > 0) sb.append("  ");
      int start = sb.length();
      sb.append(AlarmMath.dayLabel(dow));
      int color = (days & AlarmMath.dayBit(dow)) != 0 ? onColor : DAY_OFF;
      sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
    TextView t = text("", 26, onColor);
    t.setText(sb);
    t.setSingleLine(true);
    return t;
  }

  private void onTick() {
    handler.removeCallbacks(tick);
    long delay = refresh();
    if (delay > 0) handler.postDelayed(tick, delay);
  }

  private long refresh() {
    long now = System.currentTimeMillis();
    boolean ringing = AlarmService.isRinging();
    Alarm snoozed = ringing ? null : Alarm.snoozed(this);
    boolean snoozing = snoozed != null;
    boolean alertNow = ringing || snoozing;
    boolean locked = keyguard.isKeyguardLocked();

    // Stopped some other way (the notification's Stop), or over a locked phone with no alarm: leave.
    if (!alertNow && (wasAlert || locked)) {
      finish();
      return 0;
    }
    wasAlert = alertNow;

    if (alertNow) {
      if (dialog != null && dialog.isShowing()) dialog.dismiss();
      dialog = null;
      alert.setVisibility(View.VISIBLE);
      home.setVisibility(View.GONE);
      alertName.setText(ringing ? ringingNames() : snoozed.name);
      countdown.setText(snoozing ? AlarmMath.countdownText(snoozed.at, now) : "");
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      if (!snoozing) return 1000;
      long rem = snoozed.at - now;
      return rem > 0 ? (rem - 1) % 1000 + 15 : 250;
    }

    alert.setVisibility(View.GONE);
    home.setVisibility(View.VISIBLE);
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    // A skipped ring's time passing ends the red in the list.
    if (nextSkipEnd > 0 && now >= nextSkipEnd) fillList();

    // The system-wide next alarm, so alarms set in the Clock app show here too.
    AlarmManager.AlarmClockInfo a = getSystemService(AlarmManager.class).getNextAlarmClock();
    if (a == null) {
      nextTitle.setText(nextTitleText(""));
      next.setText("None");
    } else {
      long t = a.getTriggerTime();
      nextTitle.setText(nextTitleText(namesAt(t)));
      String when = new SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(new Date(t));
      next.setText(when + " in " + AlarmMath.durationText(t, now));
    }
    return 1000;
  }

  private CharSequence nextTitleText(String name) {
    String s = name.isEmpty() ? NEXT_PREFIX : NEXT_PREFIX + " " + name;
    SpannableString span = new SpannableString(s);
    span.setSpan(new ForegroundColorSpan(AMBER), 0, NEXT_PREFIX.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    return span;
  }

  /** Names of our alarms scheduled for {@code at} (empty if unnamed or from another app). */
  private String namesAt(long at) {
    List<String> names = new ArrayList<>();
    for (Alarm a : Alarm.load(this)) {
      if (a.at == at && !a.name.isEmpty()) names.add(a.name);
    }
    return TextUtils.join(", ", names);
  }

  /** Names of the alarms sounding now (several can be due at once); unnamed ones add nothing. */
  private String ringingNames() {
    List<String> names = new ArrayList<>();
    for (Alarm a : Alarm.load(this)) {
      if (AlarmService.sounding.contains(a.id) && !a.name.isEmpty()) names.add(a.name);
    }
    return TextUtils.join(", ", names);
  }

  private TextView text(String s, int sp, int color) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(sp);
    t.setTextColor(color);
    return t;
  }

  private int dp(int v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }
}
