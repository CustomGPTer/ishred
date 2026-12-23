// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.app.*;
import android.content.*;
import android.os.Build;

public final class ReminderReceiver extends BroadcastReceiver {
  static final long WEEK = 7 * AlarmManager.INTERVAL_DAY;

  /**
   * The next reminder time on the weekly rhythm that started at {@code anchor}. Reopening IShred
   * keeps that rhythm, so a reminder still arrives for people who open the app every few days.
   */
  static long nextAfter(long anchor, long now) {
    if (anchor <= 0 || anchor > now + WEEK) return now + WEEK;
    long weeks = (now - anchor) / WEEK + 1;
    return anchor + weeks * WEEK;
  }

  /** Called when the reminder is switched on: starts a new weekly rhythm from now. */
  public static void enable(Context c, boolean enabled) {
    if (enabled) {
      try {
        PrivateState.get(c).put("reminderAnchor", System.currentTimeMillis());
      } catch (IllegalStateException ignored) {
        // The rhythm then starts from the next scheduling call instead.
      }
    }
    schedule(c, enabled);
  }

  public static void schedule(Context c, boolean enabled) {
    AlarmManager alarm = c.getSystemService(AlarmManager.class);
    PendingIntent pi =
        PendingIntent.getBroadcast(
            c,
            31,
            new Intent(c, ReminderReceiver.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    alarm.cancel(pi);
    if (enabled)
      alarm.setInexactRepeating(
          AlarmManager.RTC_WAKEUP,
          nextAfter(PrivateState.get(c).l("reminderAnchor", 0), System.currentTimeMillis()),
          WEEK,
          pi);
  }

  @Override
  public void onReceive(Context c, Intent intent) {
    if (!PrivateState.get(c).b("reminders", false)) return;
    EraseService.channels(c);
    PendingIntent open =
        PendingIntent.getActivity(
            c,
            33, // 32 was used up to 1.0.4, without these flags.
            new Intent(c, MainActivity.class)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    if (Build.VERSION.SDK_INT < 33
        || c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == 0)
      c.getSystemService(NotificationManager.class)
          .notify(
              31,
              new Notification.Builder(c, "reminders")
                  .setSmallIcon(R.drawable.ic_notification)
                  .setContentTitle("IShred · Privacy review")
                  .setContentText(
                      "Review files when it suits you. Nothing is deleted automatically.")
                  .setContentIntent(open)
                  .setAutoCancel(true)
                  .setVisibility(Notification.VISIBILITY_SECRET)
                  .build());
  }
}
