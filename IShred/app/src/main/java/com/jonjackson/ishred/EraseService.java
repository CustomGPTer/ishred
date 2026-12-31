// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.*;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;

public final class EraseService extends Service {
  public static final String CHANNEL = "erasure", RESULTS = "results";
  static final int PROGRESS_ID = 27, RESULT_ID = 28;
  public static volatile boolean running = false, cancel = false;
  public static volatile String stage = "Ready", current = "", failure = "";
  /** Units of work for the progress bar, and the bytes really written, which are not the same. */
  public static volatile long processed = 0, total = 0, written = 0, started = 0;
  public static volatile long startedUptime = -1, finishedUptime = -1;
  public static volatile int completed = 0, folders = 0, failed = 0, pass = 0, passes = 0;

  /** The progress screen is open, so a notice about the result is not needed. */
  public static volatile boolean watched = false;
  public static volatile JSONObject lastReport;

  public static final class Job {
    public List<Storage.Item> items = new ArrayList<>();
    public String method = "random";
    public boolean verify = true, freeSpace = false;
    public String volume;
    public long reserve = 2L * 1024 * 1024 * 1024;

    /** Extra things to tell the user before this job is confirmed. */
    public final List<String> notes = new ArrayList<>();
  }

  /** A condition that must end the whole session, not only the current file. */
  static final class SessionStop extends IOException {
    SessionStop(String message) {
      super(message);
    }
  }

  private static Job pending;
  private static boolean cleaning;
  private static EraseService activeService;
  private PowerManager.WakeLock wake;
  private volatile boolean workerActive;
  private int latestStartId;
  private long startedElapsed, lastHealthCheck = -1;
  private final Handler main = new Handler(Looper.getMainLooper());

  public static synchronized boolean isBusy() {
    return running || pending != null;
  }

  public static long elapsedSeconds() {
    if (startedUptime < 0) return 0;
    long end = finishedUptime >= 0 ? finishedUptime : SystemClock.elapsedRealtime();
    return Math.max(0, end - startedUptime) / 1000;
  }

  public static synchronized boolean stage(Job j) {
    if (running || pending != null || cleaning) return false;
    pending = j;
    stage = "Queued";
    processed = total = written = 0;
    completed = folders = failed = pass = passes = 0;
    current = failure = "";
    lastReport = null;
    started = 0;
    startedUptime = finishedUptime = -1;
    return true;
  }

  public static synchronized void unstage() {
    if (!running) pending = null;
  }

  private static synchronized Job take() {
    Job j = pending;
    pending = null;
    return j;
  }

  public static void channels(Context c) {
    NotificationManager nm = c.getSystemService(NotificationManager.class);
    nm.createNotificationChannel(
        new NotificationChannel(
            CHANNEL, Str.t(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW));
    nm.createNotificationChannel(
        new NotificationChannel(
            "reminders",
            Str.t(R.string.channel_reminders),
            NotificationManager.IMPORTANCE_DEFAULT));
    nm.createNotificationChannel(
        new NotificationChannel(
            RESULTS, Str.t(R.string.channel_results), NotificationManager.IMPORTANCE_DEFAULT));
  }

  @Override
  public void onCreate() {
    super.onCreate();
    Str.init(this);
    channels(this);
  }

  /** Opens the running copy of the app on its progress screen. */
  private PendingIntent openProgress() {
    Intent open =
        new Intent(this, MainActivity.class)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("open", "progress");
    // Android can go on using the link that an older version made with the same number, 0.
    return PendingIntent.getActivity(
        this, 2, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  /** "12 completed · 1 folder removed · 0 need attention" */
  static String counts() {
    return Str.q(R.plurals.count_completed, completed, completed)
        + " · "
        + (folders > 0 ? Str.q(R.plurals.count_folders_removed, folders, folders) + " · " : "")
        + Str.q(R.plurals.count_attention, failed, failed);
  }

  private Notification notification() {
    PendingIntent stop =
        PendingIntent.getService(
            this,
            1,
            new Intent(this, EraseService.class).setAction("STOP"),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(Str.f(R.string.notice_title, Words.show(stage)))
        .setContentText(counts())
        .setContentIntent(openProgress())
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_SECRET)
        .setProgress(
            100, (int) (total <= 0 ? 0 : Math.min(100, processed * 100.0 / total)), total <= 0)
        .addAction(new Notification.Action.Builder(null, Str.t(R.string.notice_stop), stop).build())
        .build();
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    latestStartId = id;
    if (i != null && "STOP".equals(i.getAction())) {
      cancel = true;
      if (!workerActive) stopSelfResult(id);
      return START_NOT_STICKY;
    }
    if (running) return START_NOT_STICKY;
    Job job = take();
    if (job == null) {
      stopSelf();
      return START_NOT_STICKY;
    }
    running = true;
    activeService = this;
    workerActive = true;
    cancel = false;
    processed = written = 0;
    completed = folders = failed = 0;
    pass = passes = 0;
    failure = "";
    lastReport = null;
    getSystemService(NotificationManager.class).cancel(RESULT_ID);
    started = System.currentTimeMillis();
    startedElapsed = SystemClock.elapsedRealtime();
    startedUptime = startedElapsed;
    finishedUptime = -1;
    lastHealthCheck = -1;
    stage = "Preparing";
    try {
      startForeground(PROGRESS_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
      wake =
          ((PowerManager) getSystemService(POWER_SERVICE))
              .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IShred:erasure");
      wake.acquire(6 * 60 * 60 * 1000L);
    } catch (Exception e) {
      failure = "Could not start foreground processing";
      stage = "Could not start";
      running = false;
      workerActive = false;
      activeService = null;
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelfResult(id);
      return START_NOT_STICKY;
    }
    new Thread(() -> execute(job), "IShred-local-worker").start();
    return START_NOT_STICKY;
  }

  private void guard() throws Exception {
    if (cancel) throw new EraseCore.Cancelled();
    long now = SystemClock.elapsedRealtime();
    if (now - startedElapsed > 5L * 60 * 60 * 1000)
      throw new SessionStop("Session time limit reached. Review remaining items.");
    // Cancellation stays checked for every buffer; Android health queries need at most 1 Hz.
    if (lastHealthCheck >= 0 && now - lastHealthCheck < 1000) return;
    lastHealthCheck = now;
    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
    if (pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE)
      throw new SessionStop("Stopped to allow the phone to cool");
    Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    if (battery != null) {
      if (battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) >= 450)
        throw new SessionStop("Battery is too warm; allow the phone to cool");
      int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 100),
          scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
          plug = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
      if (scale > 0 && level * 100 / scale < 15 && plug == 0)
        throw new SessionStop("Battery below 15%; connect power before continuing");
    }
  }

  private long lastNotify;

  private void progress(long units, int p, int ps, String text) {
    processed = units;
    pass = p;
    passes = ps;
    stage = text;
    long now = SystemClock.elapsedRealtime();
    if (now - lastNotify > 750) {
      lastNotify = now;
      getSystemService(NotificationManager.class).notify(PROGRESS_ID, notification());
    }
  }

  /** Keeps a note of where the session is. Erasing must still work when storage is full. */
  private static boolean keepJournal(PrivateState state, JSONObject journal) {
    try {
      state.put("activeJob", journal);
      return true;
    } catch (IllegalStateException e) {
      return false;
    }
  }

  /** What one item adds to the progress bar: each byte written, and each byte read back. */
  private static long units(Storage.Item item, Patterns.Method method, boolean verify) {
    if (item.directory) return 0;
    if (method.passes() == 0) return 1;
    return Math.multiplyExact(
        Math.multiplyExact(Math.max(0, item.size), method.passes()), verify ? 2L : 1L);
  }

  private void execute(Job job) {
    PrivateState state = PrivateState.get(this);
    JSONObject payload = new JSONObject();
    JSONArray entries = new JSONArray();
    boolean interrupted = false, journalled = false;
    long logical = 0;
    int scrambled = 0;
    String overall = "Completed";
    try {
      if (state.blocked())
        throw new IOException(
            "Encrypted metadata cannot be opened. Reset app storage before continuing.");
      Patterns.Method method = Patterns.resolve(job.method);
      String scope = job.freeSpace ? "Free-space best effort" : "Selected local items";
      payload.put("id", UUID.randomUUID().toString());
      payload.put("started", started);
      payload.put("method", method.name);
      payload.put("passes", method.passes());
      payload.put("readBackRequested", !job.freeSpace && job.verify && method.passes() > 0);
      payload.put("scope", scope);
      payload.put("limitations", Storage.limitations());
      payload.put("appVersion", Reports.appVersion(this));
      JSONObject journal = new JSONObject();
      journal.put("started", started);
      journal.put("completed", 0);
      journal.put("failed", 0);
      journal.put("freeSpace", job.freeSpace);
      journal.put("scope", scope);
      journal.put("method", method.name);
      journal.put("passes", method.passes());
      journal.put(
          "note",
          "If this session is interrupted, review original files before running again. Completed"
              + " overwrites cannot be undone.");
      journalled = keepJournal(state, journal);
      if (job.freeSpace) {
        freeSpace(job, entries);
      } else {
        total = 0;
        for (Storage.Item item : job.items)
          total = Math.addExact(total, units(item, method, job.verify));
        total = Math.max(1, total);
        long base = 0;
        long lastCheckpoint = SystemClock.elapsedRealtime();
        for (int index = 0; index < job.items.size(); index++) {
          guard();
          Storage.Item item = job.items.get(index);
          current = item.name;
          JSONObject entry = new JSONObject();
          entry.put("item", index + 1);
          entry.put("kind", item.directory ? "Folder" : "File");
          entry.put("size", item.size);
          boolean touched = false;
          final long offset = base, before = written;
          if (state.b("detailedReports", false)) {
            entry.put("name", item.name);
            entry.put("location", item.ref);
          }
          try {
            guard();
            if (item.directory) {
              if (item.localFile()) {
                if (Storage.delete(this, item)) scrambled++;
                entry.put("status", "Empty folder removed");
                folders++;
              } else entry.put("status", "Folder retained; only reviewed contents were processed");
            } else {
              Storage.validate(this, item);
              if (method.passes() > 0) {
                try (Storage.Access access = new Storage.Access(this, item)) {
                  touched = true;
                  EraseCore.Result result =
                      EraseCore.overwrite(
                          access,
                          item.size,
                          method,
                          job.verify,
                          this::guard,
                          (w, checked, p, ps, s) -> {
                            written = before + w;
                            progress(offset + w + checked, p, ps, s);
                          });
                  access.finished(item);
                  entry.put(
                      "readBack", result.verified ? "Accessible bytes matched" : "Not requested");
                }
                guard();
                if (Storage.delete(this, item)) scrambled++;
                entry.put("status", "Overwrite completed; directory entry deleted");
              } else {
                guard();
                if (Storage.delete(this, item)) scrambled++;
                progress(offset + 1, 0, 0, "Deleting");
                entry.put("status", "Deleted without overwrite");
                entry.put("readBack", "Not applicable");
              }
              logical += Math.max(0, item.size);
              completed++;
            }
          } catch (EraseCore.Cancelled | SessionStop e) {
            entry.put(
                "status",
                touched ? "Stopped; file may be partly overwritten" : "Stopped before processing");
            entry.put("bytesWritten", written - before);
            entries.put(entry);
            throw e;
          } catch (Exception e) {
            failed++;
            entry.put(
                "status", touched ? "Failed; file may be partly overwritten" : "Not processed");
            entry.put("reason", safeReason(e));
            entry.put("bytesWritten", written - before);
          }
          entries.put(entry);
          base = Math.addExact(base, units(item, method, job.verify));
          processed = base;
          journal.put("completed", completed);
          journal.put("failed", failed);
          long now = SystemClock.elapsedRealtime();
          if (now - lastCheckpoint >= 2000 || index == job.items.size() - 1) {
            journalled |= keepJournal(state, journal);
            lastCheckpoint = now;
          }
        }
      }
    } catch (EraseCore.Cancelled e) {
      overall = "Stopped";
      interrupted = true;
    } catch (Exception e) {
      failure = safeReason(e);
      overall = "Needs attention";
      interrupted = true;
    } finally {
      finishedUptime = SystemClock.elapsedRealtime();
      if (failed > 0 && overall.equals("Completed")) overall = "Completed with issues";
      JSONObject signed = null;
      try {
        payload.put("finished", System.currentTimeMillis());
        payload.put("status", overall);
        payload.put("completed", completed);
        payload.put("foldersRemoved", folders);
        payload.put("failed", failed);
        payload.put("bytesWritten", written);
        payload.put("namesScrambled", scrambled);
        payload.put("elapsedMillis", Math.max(0, finishedUptime - startedElapsed));
        payload.put("logicalBytesRemoved", logical);
        payload.put("interrupted", interrupted);
        if (!job.freeSpace)
          payload.put("remaining", Math.max(0, job.items.size() - entries.length()));
        if (!failure.isEmpty()) payload.put("reason", failure);
        if (!journalled)
          payload.put(
              "journalNote",
              "Storage was too full to keep a running record of this session.");
        payload.put("entries", entries);
        signed = state.sign(payload);
        lastReport = signed;
      } catch (Exception e) {
        addFailure("The signed report could not be made.");
      }
      // Cleared on its own, so that a report that cannot be saved is not taken for an interruption.
      keepJournal(state, new JSONObject());
      if (signed != null && state.b("history", true))
        try {
          state.report(signed);
        } catch (Exception e) {
          addFailure(
              "The report could not be saved. Export it from this screen before closing IShred.");
        }
      stage = overall;
      current = "";
      try {
        if (wake != null && wake.isHeld()) wake.release();
      } catch (Exception ignored) {
      }
      main.post(
          () -> {
            stopForeground(STOP_FOREGROUND_REMOVE);
            announce();
            stopSelfResult(latestStartId);
            workerActive = false;
            synchronized (EraseService.class) {
              if (activeService == this) {
                activeService = null;
                running = false;
              }
            }
          });
    }
  }

  private static void addFailure(String text) {
    failure = failure.isEmpty() ? text : failure + " " + text;
  }

  /** Says how the session ended, unless the user is already looking at the result. */
  private void announce() {
    if (watched) return;
    int title =
        stage.equals("Completed")
            ? R.string.notice_finished
            : stage.equals("Completed with issues")
                ? R.string.notice_issues
                : stage.equals("Stopped") ? R.string.notice_stopped : R.string.notice_attention;
    String text = failure.isEmpty() ? counts() : Words.join(Words.reason(failure), counts());
    getSystemService(NotificationManager.class)
        .notify(
            RESULT_ID,
            new Notification.Builder(this, RESULTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(Str.f(R.string.notice_title, Str.t(title)))
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openProgress())
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .build());
  }

  private String safeReason(Exception e) {
    if (e instanceof android.system.ErrnoException)
      return "Storage refused this operation (" + ((android.system.ErrnoException) e).errno + ")";
    String m = e.getMessage();
    if (m == null) return "Storage operation failed";
    if (m.contains("/") || m.contains("content:"))
      return "Storage access failed; check permissions and that the item still exists";
    return m;
  }

  private void freeSpace(Job job, JSONArray entries) throws Exception {
    if (job.volume == null) throw new IOException("No storage volume selected");
    File parent = new File(job.volume);
    boolean permitted = false;
    for (File f : getExternalFilesDirs(null))
      if (f != null && f.getCanonicalPath().equals(parent.getCanonicalPath())) permitted = true;
    if (!permitted) throw new IOException("Invalid free-space location");
    long reserve = Math.max(1024L * 1024 * 1024, job.reserve);
    long available = parent.getUsableSpace();
    if (available <= reserve + 16L * 1024 * 1024)
      throw new IOException("Not enough free space above the reserved margin");
    total = available - reserve;
    stage = "Free-space overwrite";
    File folder = new File(parent, "ishred-temporary-" + UUID.randomUUID());
    if (!folder.mkdir()) throw new IOException("Cannot create temporary working area");
    byte[] buf = new byte[131072];
    SecureRandom random = new SecureRandom();
    List<File> files = new ArrayList<>();
    Exception problem = null;
    try {
      int n = 0;
      while (processed < total) {
        guard();
        if (parent.getUsableSpace() <= reserve + buf.length) break;
        File chunk = new File(folder, "part-" + (n++));
        files.add(chunk);
        try (RandomAccessFile out = new RandomAccessFile(chunk, "rw")) {
          for (int j = 0; j < 64 && processed < total; j++) {
            guard();
            if (parent.getUsableSpace() <= reserve + buf.length) break;
            int count = (int) Math.min(buf.length, total - processed);
            random.nextBytes(buf);
            out.write(buf, 0, count);
            written += count;
            progress(written, 1, 1, "Free-space overwrite");
          }
          out.getFD().sync();
        }
      }
      if (processed == 0)
        throw new IOException("No free space above the reserve was available to overwrite");
      completed = 1;
    } catch (Exception e) {
      problem = e;
      throw e;
    } finally {
      Arrays.fill(buf, (byte) 0);
      int leftovers = 0;
      for (File f : files) if (f.exists() && !f.delete()) leftovers++;
      if (folder.exists() && !folder.delete()) leftovers++;
      JSONObject e = new JSONObject();
      e.put("kind", "Temporary free-space data");
      e.put("bytesWritten", written);
      e.put("targetBytes", total);
      e.put("stoppedAtReservedMargin", problem == null && written < total);
      e.put(
          "cleanup",
          leftovers == 0 ? "Temporary data removed" : "Temporary cleanup needs attention");
      e.put("verification", "No physical-flash verification possible");
      entries.put(e);
      if (leftovers > 0 && problem == null)
        throw new IOException(
            "Some temporary data could not be removed; use temporary cleanup in Tools");
    }
  }

  public static long cleanup(Context c) {
    synchronized (EraseService.class) {
      if (running || pending != null || cleaning) return -1;
      cleaning = true;
    }
    try {
      long bytes = 0;
      for (File p : c.getExternalFilesDirs(null)) {
        if (p == null) continue;
        File[] dirs =
            p.listFiles(f -> f.isDirectory() && f.getName().startsWith("ishred-temporary-"));
        if (dirs == null) continue;
        for (File d : dirs) {
          try {
            if (!d.getAbsolutePath().equals(d.getCanonicalPath())) continue;
          } catch (IOException e) {
            continue;
          }
          File[] chunks = d.listFiles();
          if (chunks != null)
            for (File f : chunks) {
              if (!f.getName().matches("part-[0-9]+") || !f.isFile()) continue;
              long size = f.length();
              if (f.delete()) bytes += size;
            }
          d.delete();
        }
      }
      return bytes;
    } finally {
      synchronized (EraseService.class) {
        cleaning = false;
      }
    }
  }

  @Override
  public void onTimeout(int startId, int fgsType) {
    cancel = true;
    failure = "Android stopped this long-running session. Review remaining files.";
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  @Override
  public void onDestroy() {
    if (workerActive && activeService == this) cancel = true;
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent i) {
    return null;
  }
}
