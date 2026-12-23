// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

public final class MainActivity extends Activity {
  private PrivateState state;
  private LinearLayout root, body, header, nav;
  private ScrollView scroll;
  private int bg, surface, line, ink, muted, accent = Design.GREEN;
  private boolean light, unlocked, authBusy = false, busy = false, loading, verify = true;
  private volatile boolean stopped;
  private String route = "home", method = "random", category = "all", sort = "name", query = "";
  private File browser;
  private final LinkedHashMap<String, Storage.Item> selected = new LinkedHashMap<>();
  private final List<Storage.Item> listing = new ArrayList<>();
  private JSONObject exportReport;
  private boolean exportPdf;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();

  /** PIN checks have their own thread, so that unlocking never waits for a scan or a preview. */
  private final ExecutorService locksmith = Executors.newSingleThreadExecutor();

  private final ThreadPoolExecutor painter =
      new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
  private final android.util.LruCache<String, Bitmap> previews =
      new android.util.LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
          return value.getByteCount();
        }
      };

  /** Outlives a screen that Android rebuilds, so that a selection is still saved as it closes. */
  private static final ExecutorService KEEPER = Executors.newSingleThreadExecutor();

  /** The selection of a screen that Android closed but may bring back in this same process. */
  private static List<Storage.Item> keptSelection;

  private static JSONObject keptExport;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private volatile int generation = 0;
  private long backgroundAt = -1;
  private CancellationSignal biometricSignal;
  private final Deque<Runnable> afterAuth = new ArrayDeque<>();
  private final List<Dialog> ownedDialogs = new ArrayList<>();
  private Design.Ring ring;
  private TextView progressStatus, progressDetail;
  private boolean showingRun = false;
  private boolean progressWasBusy;
  private boolean interruptionPending;
  private long tidied;

  /** Where Back goes from a screen that is not on the bottom bar. */
  private final Map<String, String> origin = new HashMap<>();

  private final Map<String, Integer> positions = new HashMap<>();
  private String shown;
  private TextView reviewButton;
  private static final int PICK_FILES = 101, PICK_FOLDER = 102, EXPORT = 103;
  private static final int ASK_NOTICES = 8, ASK_STORAGE = 9, ASK_CONTACTS = 10, ASK_REMINDER = 11;

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    state = PrivateState.get(this);
    method = state.s("defaultMethod", "random");
    verify = state.b("verify", true);
    unlocked = !state.b("lock", false);
    EraseService.channels(this);
    if (state.b("reminders", false)) ReminderReceiver.schedule(this, true);
    if (saved == null) {
      keptSelection = null;
      keptExport = null;
    }
    if (saved != null) restore(saved);
    else if (!state.b("welcomed", false)) route = "welcome";
    configureWindow();
    if (route.equals("browser")) loadListing();
    render();
    // Animated opening on a cold start (2.5 s), over whatever screen is underneath.
    boolean showing =
        saved == null
            && !openingOff
            && state.b("motion", true)
            && OpeningView.show(
                this,
                "IShred",
                "Secure file eraser",
                bg,
                ink,
                accent,
                0xFF0C1B20,
                0,
                R.drawable.ic_launcher,
                null);
    if (saved == null) openRequested(getIntent());
    JSONObject journal = state.object("activeJob");
    boolean interrupted =
        journal.has("started")
            && !EraseService.isBusy()
            && !journal.optBoolean("acknowledged", false);
    worker.execute(() -> housekeeping(interrupted, saved == null, showing ? 2700 : 700));
  }

  private static final Object TIDYING = new Object();

  /** Slow start-up jobs: old data, leftover free-space files and access that is not needed. */
  private void housekeeping(boolean interrupted, boolean fresh, long delay) {
    if (state.blocked()) return;
    state.migrate();
    // A screen that is rebuilt straight away starts this again while the first is still working.
    if (interrupted)
      synchronized (TIDYING) {
        recordInterruption();
      }
    if (fresh) {
      state.deleteRecord("draft");
      state.deleteRecord("export");
      releaseUnused(new HashSet<>());
    }
    long removed = EraseService.cleanup(this);
    if (interrupted || removed > 0)
      handler.postDelayed(
          () -> {
            tidied = Math.max(0, removed);
            interruptionPending = true;
            showInterruptedNotice();
          },
          delay);
  }

  /** A session that Android ended leaves a short report, made from its last saved note. */
  private void recordInterruption() {
    try {
      JSONObject journal = state.object("activeJob");
      if (journal.optBoolean("recorded", false) || !state.b("history", true)) return;
      JSONObject p = new JSONObject();
      p.put("id", UUID.randomUUID().toString());
      p.put("started", journal.optLong("started"));
      p.put("finished", journal.optLong("started"));
      p.put("status", "Interrupted");
      p.put("scope", journal.optString("scope", "Selected local items"));
      p.put("method", journal.optString("method", "Not recorded"));
      p.put("passes", journal.optInt("passes"));
      p.put("completed", journal.optInt("completed"));
      p.put("failed", journal.optInt("failed"));
      p.put("interrupted", true);
      p.put("appVersion", Reports.appVersion(this));
      p.put("limitations", Storage.limitations());
      p.put(
          "reason",
          "Android ended this session. The finishing time, bytes written and later items are not"
              + " known. The counts are from the last saved note.");
      state.report(state.sign(p));
      journal.put("recorded", true);
      state.put("activeJob", journal);
    } catch (Exception ignored) {
      // The notice on screen still tells the user.
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putString("route", route);
    out.putString("method", method);
    out.putBoolean("verify", verify);
    out.putString("category", category);
    out.putString("sort", sort);
    out.putString("query", query);
    out.putBoolean("exportPdf", exportPdf);
    if (browser != null) out.putString("browser", browser.getPath());
    if (state.blocked()) return;
    // Thousands of paths would not fit in the Bundle, so they go in an encrypted file.
    List<Storage.Item> items = new ArrayList<>(selected.values());
    keptSelection = items;
    keptExport = exportReport;
    PrivateState store = state;
    KEEPER.execute(
        () -> {
          try {
            if (items.isEmpty()) store.deleteRecord("draft");
            else {
              JSONArray refs = new JSONArray();
              for (Storage.Item i : items) refs.put(i.ref);
              store.saveRecord("draft", new JSONObject().put("refs", refs));
            }
          } catch (Exception ignored) {
          }
        });
  }

  private void restore(Bundle saved) {
    route = saved.getString("route", "home");
    method = saved.getString("method", method);
    verify = saved.getBoolean("verify", verify);
    category = saved.getString("category", "all");
    sort = saved.getString("sort", "name");
    query = saved.getString("query", "");
    exportPdf = saved.getBoolean("exportPdf");
    exportReport = keptExport;
    String folder = saved.getString("browser");
    if (folder != null) browser = new File(folder);
    if ((route.equals("progress") && !EraseService.isBusy() && EraseService.lastReport == null)
        || (route.equals("browser") && !Storage.broad(this))) route = "home";
    if (keptSelection != null) {
      for (Storage.Item i : keptSelection) selected.put(i.ref, i);
      return;
    }
    worker.execute(
        () -> {
          JSONObject draft = state.record("draft");
          if (draft == null || draft.optJSONArray("refs") == null) return;
          Found found = find(draft.optJSONArray("refs"));
          handler.post(
              () -> {
                for (Storage.Item i : found.items) if (!selected(i.ref)) select(i);
                if (route.equals("erase") || route.equals("browser")) render();
              });
        });
  }

  /** Gives back access to picked files that nothing needs any more. */
  private void tidyAccess() {
    Set<String> needed = new HashSet<>(selected.keySet());
    worker.execute(() -> releaseUnused(needed));
  }

  private void releaseUnused(Set<String> needed) {
    if (EraseService.isBusy()) return;
    ContentResolver resolver = getContentResolver();
    List<UriPermission> held = resolver.getPersistedUriPermissions();
    if (held.isEmpty()) return;
    JSONArray presets = state.array("presets");
    for (int n = 0; n < presets.length(); n++) {
      JSONArray refs = state.presetRefs(presets.optJSONObject(n));
      if (refs == null) return; // Without knowing what a preset needs, take nothing away.
      for (int i = 0; i < refs.length(); i++) needed.add(refs.optString(i));
    }
    for (UriPermission p : held) {
      String uri = p.getUri().toString();
      boolean wanted = needed.contains(uri);
      for (Iterator<String> it = needed.iterator(); !wanted && it.hasNext(); )
        wanted = it.next().startsWith(uri + "/document/");
      if (!wanted)
        try {
          resolver.releasePersistableUriPermission(
              p.getUri(),
              (p.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
                  | (p.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0));
        } catch (Exception ignored) {
        }
    }
  }

  private static final class Found {
    final List<Storage.Item> items = new ArrayList<>();
    int missing;
  }

  /** Looks saved places up again. Anything that has gone is counted, not treated as a failure. */
  private Found find(JSONArray refs) {
    Found found = new Found();
    for (int n = 0; n < refs.length(); n++)
      try {
        String ref = refs.getString(n);
        found.items.add(
            ref.startsWith("/")
                ? Storage.fileItem(this, new File(ref))
                : Storage.uriItem(this, Uri.parse(ref)));
      } catch (Exception e) {
        found.missing++;
      }
    return found;
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    openRequested(intent);
  }

  /** The screen is open to other apps, so this one value is all that it accepts. */
  private void openRequested(Intent intent) {
    if (intent == null || !"progress".equals(intent.getStringExtra("open"))) return;
    intent.removeExtra("open");
    if (EraseService.isBusy() || EraseService.lastReport != null) go("progress");
  }

  private void showInterruptedNotice() {
    if (!interruptionPending || !unlocked || stopped || isFinishing() || EraseService.isBusy())
      return;
    interruptionPending = false;
    JSONObject journal = state.object("activeJob");
    boolean session = journal.has("started") && !journal.optBoolean("acknowledged", false);
    String text = "";
    if (session && !journal.optBoolean("freeSpace", false))
      text =
          "Android ended the previous session. Some items may already be partly or fully"
              + " overwritten. Review the original selection before starting again. Completed"
              + " overwrites cannot be undone.\n\n"
              + journal.optInt("completed")
              + " items had completed before the last saved checkpoint.";
    if (session && journal.optBoolean("freeSpace", false))
      text = "Android ended the free-space overwrite before it finished. Your files were not touched.";
    if (tidied > 0)
      text +=
          (text.isEmpty() ? "" : "\n\n")
              + "IShred has removed "
              + size(tidied)
              + " of random data that a free-space overwrite had left on the phone. That space is"
              + " free again.";
    if (text.isEmpty()) return;
    dialog(session ? "Previous session interrupted" : "Temporary data removed")
        .setMessage(text)
        .setPositiveButton(
            "Got it",
            (a, b) -> {
              JSONObject latest = state.object("activeJob");
              if (!latest.has("started")) return;
              try {
                latest.put("acknowledged", true);
                saveSetting("activeJob", latest);
              } catch (org.json.JSONException ignored) {
              }
            })
        .show();
  }

  private int d(float n) {
    return Design.dp(this, n);
  }

  private void configureWindow() {
    String theme = state.s("theme", "system");
    light =
        theme.equals("light")
            || (theme.equals("system")
                && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_NO);
    bg = light ? Color.rgb(243, 248, 246) : theme.equals("amoled") ? Color.BLACK : Design.DARK;
    surface = light ? Color.WHITE : Color.rgb(19, 33, 37);
    line = light ? 0xFFDCE8E1 : 0xFF253B3E;
    ink = light ? 0xFF102D28 : 0xFFF1F8F5;
    muted = light ? 0xFF526B64 : 0xFF9DB3AD;
    accent = light ? 0xFF087D53 : Design.GREEN;
    getWindow()
        .setFlags(
            state.b("screenPrivacy", true) ? WindowManager.LayoutParams.FLAG_SECURE : 0,
            WindowManager.LayoutParams.FLAG_SECURE);
    getWindow().setStatusBarColor(bg);
    getWindow().setNavigationBarColor(bg);
    if (Build.VERSION.SDK_INT >= 30) {
      getWindow().setDecorFitsSystemWindows(false);
      getWindow().getDecorView();
      if (getWindow().getInsetsController() != null)
        getWindow()
            .getInsetsController()
            .setSystemBarsAppearance(
                light
                    ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    : 0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
    } else
      getWindow()
          .getDecorView()
          .setSystemUiVisibility(
              View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                  | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                  | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                  | (light
                      ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                          | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                      : 0));
  }

  private TextView text(String s, int sp, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s);
    t.setTextSize(sp);
    t.setTextColor(color);
    t.setFontFeatureSettings("kern");
    t.setTypeface(
        Typeface.create(
            bold ? "sans-serif-medium" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
    t.setIncludeFontPadding(false);
    t.setLineSpacing(d(3), 1);
    return t;
  }

  /** Text in a tight place grows with the system font, but only so far. */
  private TextView capped(String s, int sp, float most, int color) {
    TextView t = text(s, sp, color, true);
    android.util.DisplayMetrics m = getResources().getDisplayMetrics();
    t.setTextSize(
        android.util.TypedValue.COMPLEX_UNIT_PX, Math.min(t.getTextSize(), sp * m.density * most));
    t.setMaxLines(1);
    return t;
  }

  private static final View.AccessibilityDelegate BUTTON =
      new View.AccessibilityDelegate() {
        @Override
        public void onInitializeAccessibilityNodeInfo(
            View host, android.view.accessibility.AccessibilityNodeInfo info) {
          super.onInitializeAccessibilityNodeInfo(host, info);
          info.setClassName("android.widget.Button");
        }
      };

  /** A small text control with a full-size touch area. */
  private TextView link(String label, Runnable action) {
    TextView t = text(label, 13, accent, true);
    t.setGravity(Gravity.CENTER_VERTICAL);
    t.setMinHeight(d(48));
    t.setMinWidth(d(48));
    t.setPadding(d(8), d(8), d(8), d(8));
    t.setAccessibilityDelegate(BUTTON);
    t.setOnClickListener(v -> action.run());
    return t;
  }

  private LinearLayout col() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  private LinearLayout row() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.HORIZONTAL);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }

  private void add(LinearLayout p, View v, int h) {
    p.addView(v, new LinearLayout.LayoutParams(-1, h < 0 ? h : d(h)));
  }

  private void gap(int n) {
    Space s = new Space(this);
    add(body, s, n);
  }

  private void caption(String s) {
    TextView t = text(s, 10, accent, true);
    t.setLetterSpacing(.18f);
    add(body, t, -2);
    gap(10);
  }

  private void title(String s, String sub) {
    TextView t = text(s, 30, ink, true);
    add(body, t, -2);
    gap(9);
    if (sub != null && !sub.isEmpty()) {
      add(body, text(sub, 14, muted, false), -2);
      gap(22);
    }
  }

  private void section(String s) {
    gap(20);
    add(body, text(s, 18, ink, true), -2);
    gap(12);
  }

  private LinearLayout card() {
    LinearLayout c = col();
    c.setPadding(d(18), d(18), d(18), d(18));
    c.setBackground(Design.surface(this, surface, line, 22));
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.bottomMargin = d(12);
    body.addView(c, p);
    return c;
  }

  private void notice(String title, String message) {
    LinearLayout c = card();
    add(c, text(title, 14, accent, true), -2);
    TextView t = text(message, 13, muted, false);
    t.setPadding(0, d(8), 0, 0);
    add(c, t, -2);
  }

  private TextView button(LinearLayout p, String label, boolean primary, Runnable action) {
    TextView b = text(label, 14, primary ? (light ? Color.WHITE : 0xFF06261C) : ink, true);
    b.setGravity(Gravity.CENTER);
    b.setPadding(d(16), d(15), d(16), d(15));
    b.setMinHeight(d(54));
    b.setAccessibilityDelegate(BUTTON);
    b.setBackground(Design.ripple(this, primary ? accent : surface, primary ? accent : line, 16));
    b.setOnClickListener(
        v -> {
          if (!authBusy) action.run();
        });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.bottomMargin = d(10);
    p.addView(b, lp);
    b.setFocusable(true);
    return b;
  }

  private boolean compact() {
    return state.s("layout", "cards").equals("compact");
  }

  private void action(String icon, String title, String sub, Runnable run) {
    LinearLayout r = row();
    int tall = d(compact() ? 9 : 17);
    r.setPadding(d(16), tall, d(14), tall);
    r.setMinimumHeight(d(48));
    r.setBackground(Design.ripple(this, surface, line, 18));
    Design.Icon i = new Design.Icon(this, icon, accent);
    r.addView(i, new LinearLayout.LayoutParams(d(25), d(25)));
    LinearLayout words = col();
    words.setPadding(d(14), 0, d(8), 0);
    add(words, text(title, 15, ink, true), -2);
    if (sub != null && !sub.isEmpty()) {
      TextView desc = text(sub, 12, muted, false);
      desc.setPadding(0, d(5), 0, 0);
      add(words, desc, -2);
    }
    r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    r.addView(new Design.Icon(this, "arrow", muted), new LinearLayout.LayoutParams(d(17), d(17)));
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.bottomMargin = d(compact() ? 5 : 10);
    body.addView(r, p);
    r.setAccessibilityDelegate(BUTTON);
    r.setOnClickListener(v -> run.run());
    r.setFocusable(true);
    r.setContentDescription(title + (sub == null ? "" : ", " + sub));
  }

  private EditText input(String hint, boolean secret) {
    EditText e = new EditText(this);
    e.setHint(hint);
    e.setTextColor(ink);
    e.setHintTextColor(muted);
    e.setSingleLine(true);
    e.setPadding(d(14), d(12), d(14), d(12));
    e.setTextSize(15);
    e.setBackground(Design.surface(this, surface, line, 12));
    e.setInputType(
        secret
            ? android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            : android.text.InputType.TYPE_CLASS_TEXT);
    if (secret) e.setTransformationMethod(PasswordTransformationMethod.getInstance());
    return e;
  }

  private void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_LONG).show();
  }

  private final class GuardedBuilder extends AlertDialog.Builder {
    GuardedBuilder() {
      super(
          MainActivity.this,
          light
              ? android.R.style.Theme_Material_Light_Dialog_Alert
              : android.R.style.Theme_Material_Dialog_Alert);
    }

    @Override
    public AlertDialog create() {
      AlertDialog dlg = super.create();
      hide(dlg);
      ownedDialogs.add(dlg);
      dlg.setOnDismissListener(v -> ownedDialogs.remove(dlg));
      return dlg;
    }
  }

  /** A dialog has its own window, so it needs its own protection from screen capture. */
  private void hide(Dialog dlg) {
    if (state.b("screenPrivacy", true) && dlg.getWindow() != null)
      dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  }

  private AlertDialog.Builder dialog(String title) {
    return new GuardedBuilder().setTitle(title);
  }

  private void message(String title, String s) {
    if (!isFinishing() && !isDestroyed() && !stopped)
      dialog(title).setMessage(s).setPositiveButton("Got it", null).show();
  }

  private boolean saveSetting(String key, Object value) {
    try {
      state.put(key, value);
      return true;
    } catch (IllegalStateException e) {
      message(
          "Could not save settings",
          "Check that the phone has free storage and try again. The setting was not changed in"
              + " memory.");
      return false;
    }
  }

  private void choice(
      String title, String[] options, int selected, java.util.function.IntConsumer action) {
    dialog(title)
        .setSingleChoiceItems(
            options,
            selected,
            (dlg, n) -> {
              dlg.dismiss();
              action.accept(n);
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void go(String to) {
    // Returning to a screen that led here must not make Back go round in a circle.
    boolean returning = false;
    for (String at = route; at != null && !returning; at = origin.get(at)) returning = at.equals(to);
    if (!returning) origin.put(to, route);
    startAtTop(to);
    show(to);
  }

  private void startAtTop(String to) {
    positions.remove(to);
    if (to.equals(shown)) shown = null;
  }

  /** Changes screen without marking a new place to come back from. */
  private void show(String to) {
    route = to;
    if (Arrays.asList("home", "erase", "tools", "reports", "progress").contains(to)) origin.clear();
    if (unlocked) {
      showingRun = false;
      generation++;
    }
    render();
  }

  private void watch() {
    EraseService.watched = !stopped && unlocked && route.equals("progress");
    if (EraseService.watched)
      getSystemService(NotificationManager.class).cancel(EraseService.RESULT_ID);
  }

  private void render() {
    if (isFinishing()) return;
    configureWindow();
    watch();
    if (scroll != null && shown != null) positions.put(shown, scroll.getScrollY());
    scroll = null;
    shown = null;
    if (route.equals("welcome") && unlocked && !state.blocked()) {
      opening();
      return;
    }
    root = col();
    root.setBackgroundColor(bg);
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          int top, bottom, left, right;
          if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars =
                insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
            top = bars.top;
            bottom = Math.max(bars.bottom, ime.bottom);
            left = bars.left;
            right = bars.right;
          } else {
            top = insets.getSystemWindowInsetTop();
            bottom = insets.getSystemWindowInsetBottom();
            left = insets.getSystemWindowInsetLeft();
            right = insets.getSystemWindowInsetRight();
          }
          v.setPadding(left, top, right, bottom);
          return insets.consumeSystemWindowInsets().consumeDisplayCutout();
        });
    setContentView(root);
    root.requestApplyInsets();
    if (state.blocked()) {
      blockedScreen();
      return;
    }
    if (!unlocked) {
      lockScreen();
      return;
    }
    header = row();
    header.setPadding(d(22), d(12), d(16), d(12));
    Design.Icon logo = new Design.Icon(this, "shield", accent);
    header.addView(logo, new LinearLayout.LayoutParams(d(27), d(31)));
    TextView brand = capped("IShred", 22, 1.3f, ink);
    brand.setPadding(d(10), 0, 0, 0);
    header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
    TextView badge = capped("OFFLINE", 10, 1.3f, accent);
    badge.setLetterSpacing(.12f);
    badge.setPadding(d(10), d(7), d(10), d(7));
    badge.setBackground(Design.surface(this, light ? 0xFFE5F6EE : 0xFF17382D, line, 12));
    header.addView(badge);
    FrameLayout settings = new FrameLayout(this);
    Design.Icon cog = new Design.Icon(this, "settings", ink);
    FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(d(23), d(23), Gravity.CENTER);
    settings.addView(cog, cp);
    header.addView(settings, new LinearLayout.LayoutParams(d(48), d(48)));
    settings.setContentDescription("Settings");
    settings.setAccessibilityDelegate(BUTTON);
    settings.setOnClickListener(v -> go("settings"));
    add(root, header, -2);
    scroll = new ScrollView(this);
    shown = route;
    reviewButton = null;
    fileRows = null;
    final int position = positions.containsKey(route) ? positions.get(route) : 0;
    if (position > 0) {
      final ScrollView here = scroll;
      here.addOnLayoutChangeListener(
          new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(
                View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
              here.removeOnLayoutChangeListener(this);
              here.scrollTo(0, position);
            }
          });
    }
    scroll.setFillViewport(true);
    scroll.setClipToPadding(false);
    body = col();
    body.setPadding(d(24), d(14), d(24), d(20));
    scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    if (EraseService.isBusy() && !(route.equals("progress"))) {
      button(body, "Erasure in progress · View", true, () -> go("progress"));
    }
    switch (route) {
      case "erase":
        eraseScreen();
        break;
      case "tools":
        toolsScreen();
        break;
      case "reports":
        reportsScreen();
        break;
      case "settings":
        settingsScreen();
        break;
      case "browser":
        browserScreen();
        break;
      case "progress":
        progressScreen();
        break;
      case "help":
        helpScreen();
        break;
      case "protected":
        protectedScreen();
        break;
      case "presets":
        presetsScreen();
        break;
      default:
        home();
    }
    nav = row();
    nav.setPadding(d(8), d(8), d(8), d(8));
    nav.setBackground(Design.surface(this, bg, line, 0));
    String[] names = {"Home", "Erase", "Tools", "Reports"},
        icons = {"home", "erase", "tools", "reports"},
        routes = {"home", "erase", "tools", "reports"};
    for (int n = 0; n < 4; n++) {
      final String target = routes[n];
      boolean active =
          route.equals(target)
              || (n == 2
                  && Arrays.asList("settings", "help", "protected", "presets")
                      .contains(route))
              || (n == 1 && (route.equals("browser") || route.equals("progress")));
      LinearLayout cell = col();
      cell.setGravity(Gravity.CENTER);
      cell.setPadding(d(4), d(6), d(4), d(5));
      FrameLayout pill = new FrameLayout(this);
      if (active) pill.setBackground(Design.shape(light ? 0xFFD3F0E2 : 0xFF17352E, 16, this));
      pill.addView(
          new Design.Icon(this, icons[n], active ? accent : muted),
          new FrameLayout.LayoutParams(d(23), d(23), Gravity.CENTER));
      cell.addView(pill, new LinearLayout.LayoutParams(d(60), d(32)));
      TextView label = text(names[n], 10, active ? accent : muted, active);
      label.setGravity(Gravity.CENTER);
      label.setPadding(0, d(5), 0, 0);
      label.setMaxLines(1);
      // Shrink a large system font just enough for the word to fit its quarter of the bar.
      float room = getResources().getDisplayMetrics().widthPixels / 4f - d(20);
      float wide = label.getPaint().measureText(names[n]);
      if (wide > room)
        label.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_PX, label.getTextSize() * room / wide);
      add(cell, label, -2);
      cell.setMinimumHeight(d(64));
      LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, -2, 1);
      np.setMargins(d(3), 0, d(3), 0);
      nav.addView(cell, np);
      cell.setContentDescription(names[n] + (active ? ", selected" : ""));
      cell.setFocusable(true);
      cell.setOnClickListener(v -> go(target));
    }
    add(root, nav, -2);
    if (state.b("motion", true)
        && ValueAnimator.areAnimatorsEnabled()
        && !route.equals("progress")) {
      body.setAlpha(.2f);
      body.animate().alpha(1).setDuration(180).start();
    }
  }

  private void blockedScreen() {
    body = col();
    body.setPadding(d(24), d(40), d(24), d(20));
    ScrollView s = new ScrollView(this);
    s.addView(body);
    root.addView(s, new LinearLayout.LayoutParams(-1, -1));
    title(
        state.unavailable ? "Settings could not be opened" : "Encrypted settings unavailable",
        state.unavailable
            ? "Android's key store did not answer. This can be a passing fault. Erasing is blocked"
                + " until your protected folders and app lock can be read."
            : "IShred could not authenticate its saved settings. Erasure is blocked to avoid"
                + " bypassing an existing app lock.");
    if (state.unavailable) {
      button(
          body,
          "Try again",
          true,
          () -> {
            PrivateState.reopen();
            finish();
            startActivity(new Intent(this, MainActivity.class));
          });
      notice(
          "Your settings are still saved",
          "If this keeps happening, restart the phone and open IShred again. Clearing the app's"
              + " data is a last resort, because it removes your settings, protected folders,"
              + " presets and reports.");
    } else
      notice(
          "Your original files are unaffected",
          "To reset IShred, use Android Settings → Apps → IShred → Storage → Clear data. This"
              + " removes IShred settings and reports, not your original media or files.");
  }

  private void opening() {
    LinearLayout screen = col();
    screen.setGravity(Gravity.CENTER);
    screen.setPadding(d(36), d(40), d(36), d(40));
    screen.setBackground(
        new GradientDrawable(
            GradientDrawable.Orientation.TL_BR, new int[] {0xFF071719, 0xFF12342B, 0xFF081317}));
    Design.Shield hero = new Design.Shield(this, state.b("motion", true));
    screen.addView(hero, new LinearLayout.LayoutParams(d(235), d(235)));
    TextView logo = text("IShred", 45, 0xFFF1F8F5, true);
    logo.setGravity(Gravity.CENTER);
    add(screen, logo, -2);
    TextView sub = text("PRIVACY BY DESIGN", 11, Design.GREEN, true);
    sub.setLetterSpacing(.2f);
    sub.setGravity(Gravity.CENTER);
    sub.setPadding(0, d(16), 0, d(32));
    add(screen, sub, -2);
    TextView detail =
        text(
            "Your device. Your data. Your choice.\nOffline erasure, thoughtfully designed.",
            15,
            0xFFB4CCC3,
            false);
    detail.setGravity(Gravity.CENTER);
    add(screen, detail, -2);
    View sp = new Space(this);
    add(screen, sp, 40);
    button(
        screen,
        "Explore IShred",
        true,
        () -> {
          saveSetting("welcomed", true);
          route = "home";
          render();
          message(
              "Welcome to IShred",
              "Choose files in their original locations. IShred never imports or keeps copies of"
                  + " your media.\n\n"
                  + Storage.limitations()
                  + "\n\nYou can enable an app lock in Settings.");
        });
    ScrollView intro = new ScrollView(this);
    intro.setFillViewport(true);
    intro.setBackground(screen.getBackground());
    intro.addView(screen, new ScrollView.LayoutParams(-1, -2));
    intro.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          v.setPadding(
              insets.getSystemWindowInsetLeft(),
              insets.getSystemWindowInsetTop(),
              insets.getSystemWindowInsetRight(),
              insets.getSystemWindowInsetBottom());
          return insets.consumeSystemWindowInsets().consumeDisplayCutout();
        });
    setContentView(intro);
    intro.requestApplyInsets();
  }

  private void home() {
    caption("PRIVATE BY DESIGN");
    LinearLayout hero = col();
    hero.setGravity(Gravity.CENTER);
    Design.Shield shield = new Design.Shield(this, state.b("motion", true));
    hero.addView(shield, new LinearLayout.LayoutParams(d(170), d(170)));
    TextView heading = text("Leave less behind.", 31, ink, true);
    heading.setGravity(Gravity.CENTER);
    add(hero, heading, -2);
    TextView sub =
        text(
            "Thoughtful erasure. Complete control.\nNo accounts. No internet connection.",
            14,
            muted,
            false);
    sub.setPadding(0, d(12), 0, d(22));
    sub.setGravity(Gravity.CENTER);
    add(hero, sub, -2);
    add(body, hero, -2);
    button(body, "Choose files to erase", true, () -> pickFiles("*/*"));
    LinearLayout storage = card();
    File f = Environment.getExternalStorageDirectory();
    long all = f.getTotalSpace(), free = f.getUsableSpace();
    LinearLayout values = row();
    values.addView(text("Device storage", 14, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
    values.addView(text(size(free) + " free", 12, accent, true));
    add(storage, values, -2);
    ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    bar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
    bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(line));
    bar.setMax(1000);
    bar.setProgress(all > 0 ? (int) ((all - free) * 1000.0 / all) : 0);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, d(9));
    bp.topMargin = d(12);
    bp.bottomMargin = d(9);
    storage.addView(bar, bp);
    add(
        storage,
        text(size(Math.max(0, all - free)) + " used of " + size(all), 12, muted, false),
        -2);
    action(
        "folder",
        "Browse files",
        "Select in place. Nothing is imported.",
        () -> browse(Environment.getExternalStorageDirectory(), "all"));
    action("media", "Photos & media", "Review photos, videos and audio", () -> mediaMenu());
    action("storage", "Advanced tools", "Free space, duplicate review and more", () -> go("tools"));
    if (state.b("lock", false))
      button(
          body,
          "Lock IShred now",
          false,
          () -> {
            unlocked = false;
            render();
          });
    gap(8);
    TextView foot = text("Offline by design · No file copies retained", 11, muted, false);
    foot.setGravity(Gravity.CENTER);
    add(body, foot, -2);
  }

  private static String size(long bytes) {
    if (bytes < 0) return "Unknown size";
    if (bytes < 1024) return bytes + " B";
    String[] units = {"KiB", "MiB", "GiB", "TiB"};
    double n = bytes;
    int u = -1;
    do {
      n /= 1024;
      u++;
    } while (n >= 1024 && u < 3);
    return String.format(Locale.UK, n >= 10 ? "%.1f %s" : "%.2f %s", n, units[u]);
  }

  private long selectedBytes() {
    long n = 0;
    for (Storage.Item i : selected.values()) if (i.size > 0) n += i.size;
    return n;
  }

  private void eraseScreen() {
    caption("SELECT · REVIEW · ERASE");
    title(
        "Your selection",
        "Choose local files or folders, then review exactly what will be processed.");
    button(body, "+ Select files", true, () -> pickFiles("*/*"));
    button(body, "+ Select a folder", false, () -> pickFolder(PICK_FOLDER));
    action(
        "folder",
        "Browse shared storage",
        "Optional broader storage permission",
        () -> browse(Environment.getExternalStorageDirectory(), "all"));
    section("Selected · " + selected.size());
    if (selected.isEmpty())
      notice(
          "Nothing selected",
          "IShred works on files in their existing locations. It does not store media or file"
              + " copies.");
    else {
      LinearLayout summary = card();
      add(summary, text(size(selectedBytes()) + " in selected files", 18, ink, true), -2);
      add(summary, text("Folder contents are counted at review.", 12, muted, false), -2);
      int max = Math.min(selected.size(), 80), n = 0;
      for (Storage.Item i : selected.values()) {
        if (n++ >= max) break;
        selectionRow(
            i,
            () -> {
              selected.remove(i.ref);
              tidyAccess();
              render();
            });
      }
      if (selected.size() > max)
        add(body, text((selected.size() - max) + " more selected items", 13, muted, false), -2);
      button(
          body,
          "Clear selection",
          false,
          () -> {
            selected.clear();
            tidyAccess();
            render();
          });
    }
    section("Erasure method");
    Patterns.Method m = Patterns.resolve(method);
    action("shield", m.name, m.description, () -> methodMenu(false));
    toggle(
        "Read-back verification",
        "Read each file again after a pass and compare it. This adds time, and does not inspect"
            + " hidden physical flash blocks.",
        verify,
        value -> {
          verify = value;
          return true;
        });
    if (!selected.isEmpty())
      button(body, busy ? "Preparing selection…" : "Review selection", true, () -> prepare());
  }

  private void selectionRow(Storage.Item i, Runnable remove) {
    LinearLayout c = card();
    if (compact()) c.setPadding(d(14), d(4), d(14), d(8));
    LinearLayout top = row();
    top.addView(
        new Design.Icon(this, i.directory ? "folder" : "file", accent),
        new LinearLayout.LayoutParams(d(22), d(22)));
    TextView name = text(i.name, 14, ink, true);
    name.setPadding(d(10), 0, 0, 0);
    top.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    TextView x = link("Remove", remove);
    x.setContentDescription("Remove " + i.name);
    top.addView(x);
    add(c, top, -2);
    TextView path = text(i.ref, 11, muted, false);
    path.setPadding(0, d(compact() ? 0 : 8), 0, 0);
    path.setTextIsSelectable(true);
    add(c, path, -2);
    if (state.s("layout", "cards").equals("detailed"))
      add(
          c,
          text(
              (i.directory ? "Folder" : size(i.size))
                  + " · "
                  + (i.modified > 0
                      ? Reports.date(i.modified < 100000000000L ? i.modified * 1000 : i.modified)
                      : "Date unavailable"),
              11,
              muted,
              false),
          -2);
  }

  /** A switch for a saved setting. */
  private void toggle(String label, String detail, String key, boolean def) {
    toggle(
        label,
        detail,
        state.b(key, def),
        value -> {
          if (!saveSetting(key, value)) return false;
          if (key.equals("screenPrivacy")) configureWindow();
          if (key.equals("verify")) verify = value;
          if (key.equals("reminders")) {
            ReminderReceiver.enable(this, value);
            if (value) checkReminderNotices();
          }
          return true;
        });
  }

  private void toggle(
      String label,
      String detail,
      boolean now,
      java.util.function.Predicate<Boolean> change) {
    LinearLayout c = card();
    LinearLayout top = row();
    TextView t = text(label, 14, ink, true);
    top.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
    Switch s = new Switch(this);
    s.setChecked(now);
    s.setContentDescription(label);
    s.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
    s.setMinHeight(d(48));
    top.addView(s);
    add(c, top, -2);
    if (detail != null) {
      TextView sub = text(detail, 12, muted, false);
      sub.setPadding(0, d(6), 0, 0);
      add(c, sub, -2);
    }
    final boolean[] reverting = {false};
    s.setOnCheckedChangeListener(
        (v, value) -> {
          if (reverting[0] || change.test(value)) return;
          reverting[0] = true;
          s.setChecked(!value);
          reverting[0] = false;
        });
  }

  /** A reminder that Android will not show is worse than none, so say so and switch it off. */
  private void checkReminderNotices() {
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0)
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, ASK_REMINDER);
    else if (!getSystemService(NotificationManager.class).areNotificationsEnabled())
      reminderRefused();
  }

  private void reminderRefused() {
    saveSetting("reminders", false);
    ReminderReceiver.enable(this, false);
    render();
    message(
        "Reminder not switched on",
        "IShred is not allowed to show notifications, so a reminder could not appear. Allow them in"
            + " Android Settings → Apps → IShred → Notifications, then switch the reminder on"
            + " again.");
  }

  private void methodMenu(boolean defaults) {
    List<Patterns.Method> methods = Patterns.ALL;
    String[] opts = new String[methods.size() + 2];
    for (int n = 0; n < methods.size(); n++) {
      Patterns.Method m = methods.get(n);
      opts[n] = m.name + " · " + m.passes() + " pass" + (m.passes() == 1 ? "" : "es");
    }
    opts[methods.size()] = "Custom random passes…";
    opts[methods.size() + 1] = "Design an explicit pattern sequence…";
    dialog("Overwrite method")
        .setItems(
            opts,
            (dlg, n) -> {
              if (n == methods.size() + 1) {
                EditText pattern = input("FF,00,R", false);
                dialog("Explicit overwrite sequence")
                    .setMessage(
                        "Enter comma-separated passes. R means random; FF is a repeated byte;"
                            + " 924924 is a repeated three-byte pattern. Up to 50 passes. This does"
                            + " not grant standards certification or extra access to flash cells.")
                    .setView(pattern)
                    .setPositiveButton(
                        "Choose",
                        (a, b) -> {
                          try {
                            String id = Patterns.parseSequence(pattern.getText().toString()).id;
                            method = id;
                            if (defaults) saveSetting("defaultMethod", id);
                            render();
                          } catch (Exception e) {
                            toast(e.getMessage());
                          }
                        })
                    .setNegativeButton("Cancel", null)
                    .show();
              } else if (n == methods.size()) {
                EditText passes = input("1–50", false);
                passes.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
                dialog("Custom random passes")
                    .setMessage(
                        "Extra passes add writes. They do not overcome flash wear levelling.")
                    .setView(passes)
                    .setPositiveButton(
                        "Choose",
                        (a, b) -> {
                          try {
                            String id =
                                Patterns.custom(Integer.parseInt(passes.getText().toString())).id;
                            method = id;
                            if (defaults) saveSetting("defaultMethod", id);
                            render();
                          } catch (Exception e) {
                            toast("Enter a whole number from 1 to 50");
                          }
                        })
                    .setNegativeButton("Cancel", null)
                    .show();
              } else {
                method = methods.get(n).id;
                if (defaults) saveSetting("defaultMethod", method);
                render();
              }
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void pickFiles(String mime, String... types) {
    Intent i =
        new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .setType(mime)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    if (types.length > 0) i.putExtra(Intent.EXTRA_MIME_TYPES, types);
    try {
      startActivityForResult(i, PICK_FILES);
    } catch (Exception e) {
      toast("No local document picker is available");
    }
  }

  private void pickFolder(int code) {
    Intent i =
        new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    try {
      startActivityForResult(i, code);
    } catch (Exception e) {
      toast("No folder picker is available");
    }
  }

  private boolean selected(String ref) {
    return selected.containsKey(ref);
  }

  /** Adds the item, or takes it out if it is already there. False if there is no room. */
  private boolean select(Storage.Item item) {
    if (selected.remove(item.ref) != null) return true;
    if (selected.size() >= Storage.MAX_FILES) {
      toast(
          String.format(
              Locale.UK, "Only %,d items can be selected at once", Storage.MAX_FILES));
      return false;
    }
    selected.put(item.ref, item);
    return true;
  }

  private void prepare() {
    if (busy || EraseService.isBusy()) {
      toast(
          busy
              ? "Still checking the last selection"
              : "Wait until the erase that is running has finished");
      return;
    }
    if (selected.isEmpty()) {
      toast("Select files first");
      return;
    }
    List<Storage.Item> copy = new ArrayList<>(selected.values());
    if (Patterns.resolve(method).passes() > 0) {
      int fixed = 0;
      for (Storage.Item i : copy) if (i.readOnly) fixed++;
      if (fixed > 0) {
        readOnlyMessage(fixed == 1 ? "One file" : fixed + " files");
        return;
      }
    }
    busy = true;
    final int ticket = generation;
    final String reviewMethod = method;
    final boolean reviewVerify = verify;
    render();
    worker.execute(
        () -> {
          try {
            List<Storage.Item> items =
                Storage.expand(
                    this,
                    copy,
                    () ->
                        isFinishing()
                            || stopped
                            || ticket != generation
                            || Thread.currentThread().isInterrupted());
            long count = 0, bytes = 0;
            for (Storage.Item i : items) {
              if (!i.directory) {
                if (i.size < 0 && !reviewMethod.equals("delete"))
                  throw new IOException(
                      "One file has an unknown size. Overwrite cannot proceed safely.");
                count++;
                bytes = Math.addExact(bytes, Math.max(0, i.size));
              }
            }
            final long c = count, b = bytes;
            handler.post(
                () -> {
                  busy = false;
                  if (!unlocked || stopped || ticket != generation || isFinishing()) {
                    if (unlocked && !stopped) toast("Review the selection again when you are ready");
                    if (route.equals("erase")) render();
                    return;
                  }
                  render();
                  EraseService.Job job = new EraseService.Job();
                  job.items = items;
                  job.method = reviewMethod;
                  job.verify = reviewVerify;
                  job.notes.addAll(folderNotes(copy, items));
                  confirm(job, c, b);
                });
          } catch (Exception e) {
            handler.post(
                () -> {
                  busy = false;
                  if (route.equals("erase")) render();
                  if (!unlocked || stopped || ticket != generation || isFinishing()) return;
                  message(
                      "Selection needs attention",
                      e.getMessage() == null ? "Could not inspect selection" : e.getMessage());
                });
          }
        });
  }

  private void readOnlyMessage(String what) {
    if (isFinishing() || isDestroyed() || stopped) return;
    boolean allowed = Storage.broad(this);
    dialog("Read-only from that list")
        .setMessage(
            what
                + " came from a list that Android does not let apps write to, such as Recent or"
                + " Images. IShred could delete it but not overwrite it first.\n\nTo overwrite it, "
                + (allowed
                    ? "choose it in Browse files instead."
                    : "allow Storage access and choose it again. Or open the picker's menu, choose"
                        + " your phone's storage and pick the file from its folder."))
        .setPositiveButton(
            allowed ? "Browse files" : "Storage access",
            (a, b) -> {
              if (allowed) browse(Environment.getExternalStorageDirectory(), "all");
              else broadAccess();
            })
        .setNegativeButton("Not now", null)
        .show();
  }

  /** What the user should know about chosen folders before anything is erased. */
  private static List<String> folderNotes(List<Storage.Item> chosen, List<Storage.Item> items) {
    List<String> notes = new ArrayList<>();
    int kept = 0, removed = 0;
    boolean any = false;
    for (Storage.Item i : chosen) {
      any |= i.directory;
      if (i.directory && i.filter != null)
        notes.add(
            "You ticked “"
                + i.name
                + "” while only "
                + i.filter
                + " were showing. Everything in it will be erased, not only "
                + i.filter
                + ".");
    }
    for (Storage.Item i : items)
      if (i.directory) {
        if (i.localFile()) removed++;
        else kept++;
      }
    if (any) notes.add("Chosen folders include all their sub-folders and hidden files.");
    if (removed > 0)
      notes.add(
          (removed == 1 ? "1 folder" : removed + " folders")
              + " will be deleted as well, once empty.");
    if (kept > 0)
      notes.add(
          (kept == 1 ? "1 folder" : kept + " folders")
              + " chosen through Android's picker will be emptied but kept.");
    return notes;
  }

  /** Every file and folder in the job, so that nothing is erased unseen. */
  private void showFiles(List<Storage.Item> items) {
    ListView list = new ListView(this);
    list.setAdapter(
        new BaseAdapter() {
          public int getCount() {
            return items.size();
          }

          public Object getItem(int n) {
            return items.get(n);
          }

          public long getItemId(int n) {
            return n;
          }

          public View getView(int n, View old, ViewGroup parent) {
            TextView t = old instanceof TextView ? (TextView) old : text("", 13, ink, false);
            Storage.Item i = items.get(n);
            String where = i.localFile() ? i.ref : Uri.decode(i.ref);
            t.setPadding(d(22), d(9), d(22), d(9));
            t.setText(
                (i.directory ? "Folder: " : "")
                    + i.name
                    + (i.directory ? "" : " · " + size(i.size))
                    + "\n"
                    + where);
            return t;
          }
        });
    dialog(items.size() == 1 ? "1 item" : String.format(Locale.UK, "%,d items", items.size()))
        .setView(list)
        .setPositiveButton("Back to review", null)
        .show();
  }

  private void confirm(EraseService.Job job, long count, long bytes) {
    Patterns.Method m = Patterns.resolve(job.method);
    LinearLayout content = col();
    content.setPadding(d(22), d(10), d(22), d(8));
    // What will be erased comes first; the general limits follow it.
    add(
        content,
        text(
            (job.freeSpace
                    ? "Free-space best effort"
                    : (count == 1 ? "1 file" : String.format(Locale.UK, "%,d files", count))
                        + " · "
                        + size(bytes))
                + "\n"
                + (job.freeSpace ? "Fresh random temporary data" : m.name),
            15,
            ink,
            true),
        -2);
    for (String note : job.notes) {
      TextView t = text(note, 13, ink, false);
      t.setPadding(0, d(8), 0, 0);
      add(content, t, -2);
    }
    if (!job.items.isEmpty()) {
      add(content, new Space(this), 12);
      button(content, "Show every file", false, () -> showFiles(job.items));
    }
    add(
        content,
        text(
            Storage.limitations()
                + "\n\nThis operation cannot be undone. Stopping does not restore overwritten data.",
            13,
            muted,
            false),
        -2);
    CheckBox acknowledgement = new CheckBox(this);
    acknowledgement.setText(
        "I have reviewed the selection and understand deletion is irreversible.");
    acknowledgement.setTextColor(ink);
    acknowledgement.setTextSize(13);
    add(content, acknowledgement, -2);
    EditText typed = input("Type ERASE", false);
    boolean strong = count >= 100 || bytes >= 1024L * 1024 * 1024 || job.freeSpace;
    if (strong) {
      typed.setInputType(
          android.text.InputType.TYPE_CLASS_TEXT
              | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
      add(content, typed, -2);
    }
    TextView hold = text("Hold to erase · 1.5 seconds", 14, light ? Color.WHITE : 0xFF06261C, true);
    hold.setGravity(Gravity.CENTER);
    hold.setPadding(d(12), d(18), d(12), d(18));
    hold.setBackground(Design.shape(accent, 16, this));
    add(content, hold, -2);
    ScrollView container = new ScrollView(this);
    container.addView(content);
    AlertDialog dlg =
        dialog("Review & confirm").setView(container).setNegativeButton("Cancel", null).create();
    final boolean[] done = {false};
    Runnable fire =
        () -> {
          if (done[0] || !dlg.isShowing() || !unlocked || stopped) return;
          if (!acknowledgement.isChecked()
              || (strong && !typed.getText().toString().trim().equals("ERASE"))) {
            toast(
                strong
                    ? "Tick the acknowledgement and type ERASE"
                    : "Tick the acknowledgement first");
            return;
          }
          done[0] = true;
          dlg.dismiss();
          start(job);
        };
    hold.setOnTouchListener(
        (v, event) -> {
          if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            hold.setText("Keep holding…");
            handler.postDelayed(fire, 1500);
            return true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
              || event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
              || event.getActionMasked() == MotionEvent.ACTION_UP
              || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            handler.removeCallbacks(fire);
            hold.setText("Hold to erase · 1.5 seconds");
            return true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_MOVE
              && (event.getX() < 0
                  || event.getY() < 0
                  || event.getX() > v.getWidth()
                  || event.getY() > v.getHeight())) {
            handler.removeCallbacks(fire);
            hold.setText("Hold to erase · 1.5 seconds");
            return true;
          }
          return true;
        });
    // The touch listener takes every touch, so a long click here only comes from a keyboard, a
    // switch or a screen reader. It still needs the tick and, for big jobs, the typed word.
    hold.setOnLongClickListener(
        v -> {
          fire.run();
          return true;
        });
    hold.setFocusable(true);
    hold.setAccessibilityDelegate(BUTTON);
    hold.setContentDescription(
        "Hold for one and a half seconds to erase. With a keyboard, switch or screen reader, long"
            + " press.");
    dlg.setOnDismissListener(
        v -> {
          handler.removeCallbacks(fire);
          ownedDialogs.remove(dlg);
        });
    dlg.show();
  }

  private void notifications() {
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0)
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTICES);
  }

  private void start(EraseService.Job job) {
    if (!unlocked || stopped || isFinishing()) return;
    if (!EraseService.stage(job)) {
      toast(
          EraseService.isBusy()
              ? "An operation is already running"
              : "IShred is tidying up. Try again in a moment.");
      return;
    }
    notifications();
    try {
      startForegroundService(new Intent(this, EraseService.class));
      selected.clear();
      go("progress");
      handler.postDelayed(
          () -> {
            if (route.equals("progress") && unlocked) render();
          },
          250);
    } catch (Exception e) {
      EraseService.unstage();
      message("Could not start", "Keep IShred open and try again. No erasure was started.");
    }
  }

  private void progressScreen() {
    showingRun = true;
    progressWasBusy = EraseService.isBusy();
    caption("LOCAL PROCESSING");
    title(
        EraseService.isBusy() ? "Erasure in progress" : "Session finished",
        EraseService.isBusy()
            ? "You can leave this screen. Processing continues with an Android foreground"
                + " notification."
            : "Review the operation record for its actual result.");
    ring = new Design.Ring(this, accent);
    add(body, ring, 250);
    progressStatus = text(EraseService.stage, 19, ink, true);
    progressStatus.setGravity(Gravity.CENTER);
    add(body, progressStatus, -2);
    gap(16);
    progressDetail = text("", 13, muted, false);
    progressDetail.setGravity(Gravity.CENTER);
    add(body, progressDetail, -2);
    gap(24);
    if (EraseService.isBusy())
      button(
          body,
          "Stop erasure",
          false,
          () ->
              dialog("Stop erasure?")
                  .setMessage(
                      "Completed overwrites cannot be undone. The current file may already be"
                          + " partly overwritten.")
                  .setPositiveButton("Stop", (a, b) -> EraseService.cancel = true)
                  .setNegativeButton("Continue", null)
                  .show());
    else {
      JSONObject last = EraseService.lastReport;
      if (last != null) button(body, "View operation report", true, () -> reportDetail(last));
      button(body, "Choose more files", false, () -> go("erase"));
    }
    notice(
        "Shared platform limits",
        "All eraser apps with equivalent Android access face the same flash and permission limits."
            + " Read-back compares accessible bytes, not every physical flash cell.");
    updateProgress();
  }

  private final Runnable ticker =
      new Runnable() {
        public void run() {
          if (isFinishing() || stopped) return;
          if (route.equals("progress") && unlocked) {
            if (showingRun && progressWasBusy != EraseService.isBusy()) {
              tidyAccess();
              render();
            } else updateProgress();
          }
          handler.postDelayed(this, 600);
        }
      };

  private void updateProgress() {
    if (ring == null || progressStatus == null || progressDetail == null) return;
    ring.set(
        !EraseService.isBusy() && "Completed".equals(EraseService.stage)
            ? 1f
            : EraseService.total > 0
                ? (float) (EraseService.processed / (double) EraseService.total)
                : 0);
    progressStatus.setText(EraseService.stage);
    long seconds = EraseService.elapsedSeconds();
    String info =
        EraseService.counts()
            + "\n"
            + size(EraseService.written)
            + " written · "
            + String.format(Locale.UK, "%02d:%02d", seconds / 60, seconds % 60);
    if (EraseService.passes > 0)
      info += "\nPass " + EraseService.pass + " of " + EraseService.passes;
    if (!EraseService.failure.isEmpty()) info += "\n" + EraseService.failure;
    progressDetail.setText(info);
  }

  private void browse(File folder, String filter) {
    if (!Storage.broad(this)) {
      dialog("Choose storage access")
          .setMessage(
              "Use the Android picker for selected files, or optionally allow shared-storage"
                  + " browsing. Neither option gives IShred access to other apps’ private data.")
          .setPositiveButton("Storage access", (a, b) -> broadAccess())
          .setNeutralButton("Choose files", (a, b) -> pickFiles("*/*"))
          .setNegativeButton("Cancel", null)
          .show();
      return;
    }
    browser = folder;
    category = filter;
    query = "";
    listing.clear();
    loadListing();
    go("browser");
  }

  private void broadAccess() {
    try {
      if (Build.VERSION.SDK_INT >= 30)
        startActivity(
            new Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName())));
      else
        requestPermissions(
            new String[] {
              Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE
            },
            ASK_STORAGE);
    } catch (Exception e) {
      try {
        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
      } catch (Exception none) {
        toast("Open Android Settings → Special app access → All files access");
      }
    }
  }

  private void loadListing() {
    if (browser == null) return;
    File folder = browser;
    final int ticket = ++listingTicket;
    loading = true;
    worker.execute(
        () -> {
          List<Storage.Item> files = new ArrayList<>();
          String error = null;
          try {
            File[] raw = folder.listFiles();
            if (raw == null)
              throw new IOException(
                  folder.exists()
                      ? "Cannot read this folder. Check shared-storage permission."
                      : "There is no “" + folder.getName() + "” folder on this storage.");
            for (File f : raw) {
              if (ticket != listingTicket) return;
              try {
                files.add(Storage.fileItem(this, f));
              } catch (Exception ignored) {
                // Links and special files cannot be erased, so they are not listed.
              }
            }
          } catch (Exception e) {
            error = e.getMessage();
          }
          final String problem = error;
          handler.post(
              () -> {
                if (ticket != listingTicket) return;
                loading = false;
                listing.clear();
                listing.addAll(files);
                if (!route.equals("browser")) return;
                render();
                if (problem != null && unlocked) message("Folder unavailable", problem);
              });
        });
  }

  private volatile int listingTicket = 0;

  private static final String[] CATEGORIES = {
    "all", "images", "camera", "video", "audio", "documents"
  };
  private static final String[] CATEGORY_NAMES = {
    "all file types", "photos", "photos and videos", "videos", "audio files", "documents"
  };

  /** What the browser is limited to, or null when it shows every type of file. */
  private String filterName() {
    int n = Arrays.asList(CATEGORIES).indexOf(category);
    return n > 0 ? CATEGORY_NAMES[n] : null;
  }

  private LinearLayout fileRows;

  private void browserScreen() {
    caption("FILES STAY IN PLACE");
    title(
        "Browse files", browser == null ? "Select a storage location" : browser.getAbsolutePath());
    if (browser == null) {
      button(
          body,
          "Internal shared storage",
          true,
          () -> browse(Environment.getExternalStorageDirectory(), "all"));
      return;
    }
    LinearLayout actions = row();
    TextView up =
        link(
            "‹ Parent",
            () -> {
              File parent = browser.getParentFile();
              File primary = Environment.getExternalStorageDirectory();
              if (parent != null
                  && !browser.equals(primary)
                  && !browser.getPath().matches("/storage/[^/]+")) browse(parent, category);
              else toast("Choose another storage volume from Tools");
            });
    actions.addView(up, new LinearLayout.LayoutParams(0, -2, 1));
    actions.addView(link("Protect", () -> protect(browser)));
    actions.addView(link("Sort / filter", () -> browserOptions()));
    add(body, actions, -2);
    String filter = filterName();
    if (filter != null)
      add(
          body,
          link(
              "Showing only " + filter + ". Tap to show everything.",
              () -> {
                category = "all";
                render();
              }),
          -2);
    EditText search = input("Search this folder", false);
    search.setText(query);
    add(body, search, -2);
    gap(12);
    fileRows = col();
    add(body, fileRows, -2);
    gap(12);
    reviewButton = button(body, "", true, () -> go("erase"));
    selectAll = button(body, "", false, () -> selectMatching());
    populateFiles();
    search.addTextChangedListener(
        new TextWatcher() {
          public void beforeTextChanged(CharSequence s, int a, int c, int f) {}

          public void onTextChanged(CharSequence s, int a, int b, int c) {
            query = s.toString();
            // Wait for a pause in the typing instead of drawing the list for every letter.
            handler.removeCallbacks(redrawFiles);
            handler.postDelayed(redrawFiles, 200);
          }

          public void afterTextChanged(Editable e) {}
        });
  }

  private TextView selectAll;
  private final Runnable redrawFiles = () -> populateFiles();

  private void showCount() {
    if (reviewButton != null)
      reviewButton.setText(
          String.format(Locale.UK, "Review selection · %,d selected", selected.size()));
  }

  /** Selects every file that matches the search and filter, not only the rows drawn. */
  private void selectMatching() {
    try {
      Storage.Protection protection = new Storage.Protection(this);
      int kept = 0;
      for (Storage.Item i : visibleFiles()) {
        if (i.directory || selected(i.ref)) continue;
        if (protection.covers(i.ref)) kept++;
        else if (!select(i)) break;
      }
      if (kept > 0)
        toast(
            kept == 1
                ? "1 protected file was left out"
                : String.format(Locale.UK, "%,d protected files were left out", kept));
    } catch (Exception e) {
      toast("Cannot select these files");
    }
    render();
  }

  private List<Storage.Item> visibleFiles() {
    List<Storage.Item> show = new ArrayList<>();
    for (Storage.Item i : listing) {
      if (!state.b("hidden", false) && i.name.startsWith(".") && !category.equals("thumbnails"))
        continue;
      if (!i.name.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) continue;
      if (!i.directory && !matches(i.name, category)) continue;
      show.add(i);
    }
    Comparator<Storage.Item> cmp =
        sort.equals("size")
            ? Comparator.comparingLong((Storage.Item i) -> i.size).reversed()
            : sort.equals("date")
                ? Comparator.comparingLong((Storage.Item i) -> i.modified).reversed()
                : Comparator.comparing((Storage.Item i) -> i.name.toLowerCase(Locale.ROOT));
    show.sort(Comparator.comparing((Storage.Item i) -> !i.directory).thenComparing(cmp));
    return show;
  }

  private boolean matches(String name, String cat) {
    String n = name.toLowerCase(Locale.ROOT);
    switch (cat) {
      case "images":
        return n.matches(".*\\.(jpg|jpeg|png|webp|gif|heic|heif|avif|dng)$");
      case "camera":
        return matches(name, "images") || matches(name, "video");
      case "video":
        return n.matches(".*\\.(mp4|mkv|webm|mov|3gp|avi|m4v)$");
      case "audio":
        return n.matches(".*\\.(mp3|wav|flac|m4a|aac|ogg|opus|amr)$");
      case "documents":
        return n.matches(".*\\.(pdf|docx?|xlsx?|pptx?|txt|csv|json|zip|7z|epub)$");
      default:
        return true;
    }
  }

  /** A picture that starts as an icon and stays one if it cannot be read. Never saved to disk. */
  private View preview(Storage.Item i, View icon) {
    FrameLayout frame = new FrameLayout(this);
    frame.addView(icon, new FrameLayout.LayoutParams(d(25), d(25), Gravity.CENTER));
    ImageView thumb = new ImageView(this);
    thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
    thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    frame.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
    String key = i.ref + ":" + i.modified + ":" + i.size;
    Bitmap ready = previews.get(key);
    if (ready != null) {
      thumb.setImageBitmap(ready);
      icon.setVisibility(View.INVISIBLE);
      return frame;
    }
    int side = d(60);
    painter.execute(
        () -> {
          try {
            Bitmap image =
                android.media.ThumbnailUtils.createImageThumbnail(
                    new File(i.ref), new android.util.Size(side, side), null);
            handler.post(
                () -> {
                  if (!unlocked) return;
                  previews.put(key, image);
                  if (!thumb.isAttachedToWindow()) return;
                  thumb.setImageBitmap(image);
                  icon.setVisibility(View.INVISIBLE);
                });
          } catch (Exception | OutOfMemoryError ignored) {
          }
        });
    return frame;
  }

  private void populateFiles() {
    showCount();
    if (fileRows == null) return;
    fileRows.removeAllViews();
    painter.getQueue().clear();
    List<Storage.Item> show = visibleFiles();
    int files = 0;
    for (Storage.Item i : show) if (!i.directory) files++;
    if (selectAll != null) {
      selectAll.setText(
          files == 1
              ? "Select the 1 matching file"
              : String.format(Locale.UK, "Select all %,d matching files", files));
      selectAll.setVisibility(files > 0 ? View.VISIBLE : View.GONE);
    }
    if (show.isEmpty()) {
      add(
          fileRows,
          text(
              loading
                  ? "Loading this folder…"
                  : listing.isEmpty()
                      ? "This folder is empty, or Android does not let apps see inside it."
                      : "No matching items.",
              14,
              muted,
              false),
          -2);
      return;
    }
    int count = 0;
    for (Storage.Item i : show) {
      if (count++ >= 300) {
        add(
            fileRows,
            text(
                String.format(
                    Locale.UK,
                    "Showing the first 300 of %,d. Search or sort to see the others.",
                    show.size()),
                12,
                muted,
                false),
            -2);
        break;
      }
      LinearLayout r = row();
      int tall = d(compact() ? 4 : 12);
      r.setPadding(d(12), tall, d(8), tall);
      r.setBackground(Design.ripple(this, surface, line, 14));
      Design.Icon icon =
          new Design.Icon(
              this, i.directory ? "folder" : matches(i.name, "images") ? "media" : "file", accent);
      if (!i.directory && count <= 40 && state.b("previews", false) && matches(i.name, "images"))
        r.addView(preview(i, icon), new LinearLayout.LayoutParams(d(44), d(44)));
      else r.addView(icon, new LinearLayout.LayoutParams(d(25), d(25)));
      LinearLayout words = col();
      words.setPadding(d(12), 0, 0, 0);
      TextView name = text(i.name, 14, ink, true);
      add(words, name, -2);
      String detail = i.directory ? "Folder · tap to open" : size(i.size);
      if (state.s("layout", "cards").equals("detailed"))
        detail += "\n" + Reports.date(i.modified * 1000);
      add(words, text(detail, 11, muted, false), -2);
      r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
      CheckBox box = new CheckBox(this);
      box.setContentDescription("Select " + i.name);
      box.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
      box.setChecked(selected(i.ref));
      r.addView(box, new LinearLayout.LayoutParams(d(48), d(48)));
      box.setOnCheckedChangeListener(
          (v, yes) -> {
            try {
              if (yes && Storage.protectedPath(this, new File(i.ref))) {
                toast("This folder is protected");
                box.setChecked(false);
                return;
              }
              if (yes == selected(i.ref)) return;
              i.filter = i.directory ? filterName() : null;
              if (!select(i)) box.setChecked(false);
              showCount();
            } catch (Exception e) {
              box.setChecked(false);
              toast("Cannot select this item");
            }
          });
      r.setOnClickListener(
          v -> {
            if (i.directory) browse(new File(i.ref), category);
            else box.setChecked(!box.isChecked());
          });
      r.setOnLongClickListener(
          v -> {
            box.setChecked(!box.isChecked());
            return true;
          });
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
      lp.bottomMargin = d(8);
      fileRows.addView(r, lp);
    }
  }

  private void browserOptions() {
    String[] options = {
      "Name A–Z",
      "Largest first",
      "Newest first",
      "All file types",
      "Photos",
      "Photos and videos",
      "Videos",
      "Audio",
      "Documents",
      "Refresh folder"
    };
    dialog("Browse options")
        .setItems(
            options,
            (a, n) -> {
              if (n < 3) sort = new String[] {"name", "size", "date"}[n];
              else if (n < 9) category = CATEGORIES[n - 3];
              else loadListing();
              render();
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void mediaMenu() {
    String[] options = {
      "Photos · Pictures",
      "Camera files · DCIM",
      "Videos · Movies",
      "Audio · Music",
      "Documents",
      "Downloads",
      "Accessible thumbnail folders"
    };
    dialog("Media categories")
        .setItems(
            options,
            (a, n) -> {
              String[] dirs = {"Pictures", "DCIM", "Movies", "Music", "Documents", "Download"};
              String[] filters = {"images", "camera", "video", "audio", "documents", "all"};
              if (n == 6) {
                thumbnailMenu();
                return;
              }
              if (!Storage.broad(this)) {
                if (n == 1) pickFiles("*/*", "image/*", "video/*");
                else pickFiles(n == 0 ? "image/*" : n == 2 ? "video/*" : n == 3 ? "audio/*" : "*/*");
                return;
              }
              browse(new File(Environment.getExternalStorageDirectory(), dirs[n]), filters[n]);
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  /** Opens a thumbnail folder that exists, without changing the hidden-files setting. */
  private void thumbnailMenu() {
    String about =
        "Android may recreate thumbnails. Other apps’ private caches cannot be accessed by any app"
            + " with the same permissions.";
    if (!Storage.broad(this)) {
      browse(Environment.getExternalStorageDirectory(), "all");
      return;
    }
    List<File> found = new ArrayList<>();
    for (String dir : new String[] {"Pictures", "DCIM", "Movies", "Music"}) {
      File f = new File(Environment.getExternalStorageDirectory(), dir + "/.thumbnails");
      if (f.isDirectory()) found.add(f);
    }
    if (found.isEmpty()) {
      message("No thumbnail folders", "There are none that IShred can open. " + about);
      return;
    }
    String[] names = new String[found.size()];
    for (int n = 0; n < names.length; n++)
      names[n] = found.get(n).getParentFile().getName() + " thumbnails";
    dialog("Thumbnail folders")
        .setItems(
            names,
            (a, n) -> {
              browse(found.get(n), "thumbnails");
              toast(about);
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void toolsScreen() {
    caption("MORE CONTROL");
    title("Privacy tools", "Review first. Choose precisely. Erase intentionally.");
    action(
        "media",
        "Media categories",
        "Photos, video, audio, documents and downloads",
        () -> mediaMenu());
    action(
        "folder",
        "Messaging attachments",
        "Accessible WhatsApp and Telegram media",
        () -> messaging());
    action(
        "storage",
        "SD cards & USB storage",
        "Browse an available volume or use the system picker",
        () -> volumes());
    action(
        "search",
        "Find duplicate files",
        "SHA-256 comparison · shows which copy stays",
        () -> analysisMenu(true));
    action(
        "file",
        "Review large files",
        "Find larger files in a chosen location",
        () -> analysisMenu(false));
    action(
        "storage",
        "Free-space overwrite",
        "Advanced best-effort tool with reserved free space",
        () -> freeSpaceMenu());
    action(
        "shield",
        "Protected folders",
        "Exclude important locations from erasure",
        () -> go("protected"));
    action(
        "check", "Saved presets", "Save method and scope for another review", () -> go("presets"));
    action("file", "Contacts", "Explicit selection · provider deletion only", () -> contacts());
    action(
        "lock",
        "Clear current clipboard",
        "Does not erase keyboard history or other apps’ copies",
        () -> clearClipboard());
    action(
        "storage",
        "Remove leftover temporary data",
        "Only IShred’s own free-space working data",
        () -> {
          if (EraseService.isBusy()) {
            toast("Wait until the active operation ends");
            return;
          }
          worker.execute(
              () -> {
                long n = EraseService.cleanup(this);
                handler.post(
                    () ->
                        message(
                            "Temporary cleanup",
                            n < 0
                                ? "An operation is running"
                                : size(n)
                                    + " of IShred temporary data removed. No original files were"
                                    + " processed."));
              });
        });
    action("settings", "Settings", "Appearance, locking and privacy", () -> go("settings"));
    action("info", "Help & storage limits", "Included offline", () -> go("help"));
  }

  private void messaging() {
    String[] options = {"WhatsApp media", "Telegram media", "Choose a local attachment folder"};
    dialog("Messaging attachments")
        .setMessage(null)
        .setItems(
            options,
            (a, n) -> {
              if (n == 2) {
                pickFolder(PICK_FOLDER);
                return;
              }
              if (!Storage.broad(this)) {
                message(
                    "Choose accessible media",
                    "Use Select folder to choose a local messaging attachment folder. Private chat"
                        + " databases and remote backups remain outside IShred’s access.");
                pickFolder(PICK_FOLDER);
                return;
              }
              File root = Environment.getExternalStorageDirectory();
              File folder =
                  n == 0
                      ? new File(root, "Android/media/com.whatsapp/WhatsApp/Media")
                      : new File(root, "Android/media/org.telegram.messenger/Telegram");
              if (!folder.exists())
                folder = n == 0 ? new File(root, "WhatsApp/Media") : new File(root, "Telegram");
              if (!folder.exists()) {
                message(
                    "Folder not found",
                    "Choose the locally accessible media folder using Select folder. No private"
                        + " messaging data can be accessed.");
                return;
              }
              browse(folder, "all");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void volumes() {
    List<File> roots = new ArrayList<>();
    roots.add(Environment.getExternalStorageDirectory());
    for (File f : getExternalFilesDirs(null)) {
      if (f == null) continue;
      String p = f.getAbsolutePath();
      int cut = p.indexOf("/Android/");
      if (cut > 0) {
        File base = new File(p.substring(0, cut));
        if (!roots.contains(base)) roots.add(base);
      }
    }
    String[] options = new String[roots.size() + 1];
    for (int n = 0; n < roots.size(); n++)
      options[n] = n == 0 ? "Internal shared storage" : roots.get(n).getAbsolutePath();
    options[options.length - 1] = "Choose SD/USB folder with Android picker";
    dialog("Storage volumes")
        .setItems(
            options,
            (a, n) -> {
              if (n == roots.size()) pickFolder(PICK_FOLDER);
              else browse(roots.get(n), "all");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void freeSpaceMenu() {
    if (EraseService.isBusy()) {
      toast("An operation is running");
      return;
    }
    List<File> available = new ArrayList<>();
    for (File f : getExternalFilesDirs(null)) if (f != null) available.add(f);
    if (available.isEmpty()) {
      message("No writable volume", "Android has not exposed a suitable app working area.");
      return;
    }
    String[] names = new String[available.size()];
    for (int n = 0; n < names.length; n++)
      names[n] =
          available.get(n).getAbsolutePath().split("/Android/")[0]
              + " · "
              + size(available.get(n).getUsableSpace())
              + " free";
    dialog("Free-space best effort")
        .setItems(
            names,
            (a, n) -> {
              File target = available.get(n);
              long reserve =
                  Math.max(1024L * 1024 * 1024, state.l("reserveGiB", 2) * 1024L * 1024 * 1024);
              EraseService.Job job = new EraseService.Job();
              job.freeSpace = true;
              job.method = "random";
              job.volume = target.getAbsolutePath();
              job.reserve = reserve;
              messageFreeSpace(job, target);
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void messageFreeSpace(EraseService.Job job, File f) {
    dialog("Before free-space overwrite")
        .setMessage(
            "IShred will write fresh random temporary data into its own working area on this"
                + " volume, then remove it. It will leave at least "
                + size(job.reserve)
                + " free, subject to other apps using space.\n\n"
                + "It does not access previously deleted files directly and cannot guarantee which"
                + " physical flash cells are written. All apps with equivalent storage access face"
                + " these limits.\n\n"
                + "Keep the phone cool and sufficiently charged. This can take a long time and uses"
                + " storage write cycles.")
        .setPositiveButton(
            "Review", (a, b) -> confirm(job, 0, Math.max(0, f.getUsableSpace() - job.reserve)))
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void clearClipboard() {
    dialog("Clear current clipboard?")
        .setMessage(
            "Clear Android’s current clipboard item. Other apps and keyboards may retain separate"
                + " copies or history.")
        .setPositiveButton(
            "Clear clipboard",
            (a, b) -> {
              ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                  .clearPrimaryClip();
              toast("Current clipboard cleared");
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void analysisMenu(boolean duplicates) {
    if (!Storage.broad(this)) {
      message(
          "Shared-storage access needed",
          "Enable optional shared-storage browsing to review duplicates and large files. You can"
              + " still erase individually selected files without broad access.");
      return;
    }
    if (busy) {
      toast("A scan is already running");
      return;
    }
    EditText path = input("Folder path", false);
    path.setText(
        (browser == null
                ? new File(Environment.getExternalStorageDirectory(), "Download")
                : browser)
            .getAbsolutePath());
    dialog(duplicates ? "Find duplicates" : "Find large files")
        .setMessage(
            "Read file metadata"
                + (duplicates ? " and compare SHA-256 hashes" : "")
                + " in this folder and its subfolders. Nothing is deleted or selected"
                + " automatically. Protected folders are skipped.")
        .setView(path)
        .setPositiveButton(
            "Scan", (a, b) -> scanFiles(new File(path.getText().toString()), duplicates))
        .setNegativeButton("Cancel", null)
        .show();
  }

  /** One result of a scan. For a duplicate, also the copy that is not offered for erasing. */
  private static final class Match {
    final Storage.Item item, kept;

    Match(Storage.Item item, Storage.Item kept) {
      this.item = item;
      this.kept = kept;
    }
  }

  private static final class Scan {
    static final int MOST = 100000;
    static final long LARGE = 25L * 1024 * 1024;
    final AtomicBoolean cancelled = new AtomicBoolean();
    final List<Storage.Item> files = new ArrayList<>();
    final List<Match> matches = new ArrayList<>();
    final long smallest;
    int unreadable;
    boolean cutShort;

    Scan(long smallest) {
      this.smallest = smallest;
    }
  }

  private void scanFiles(File folder, boolean duplicates) {
    busy = true;
    Scan scan = new Scan(duplicates ? 1 : Scan.LARGE);
    ProgressDialog progress = new ProgressDialog(this);
    progress.setTitle(duplicates ? "Comparing files" : "Reviewing file sizes");
    progress.setMessage("Reading local files. Nothing is copied or deleted.");
    progress.setIndeterminate(true);
    progress.setButton(
        DialogInterface.BUTTON_NEGATIVE, "Cancel", (a, b) -> scan.cancelled.set(true));
    progress.setOnCancelListener(v -> scan.cancelled.set(true));
    hide(progress);
    ownedDialogs.add(progress);
    progress.setOnDismissListener(
        v -> {
          ownedDialogs.remove(progress);
          scan.cancelled.set(true);
        });
    progress.show();
    worker.execute(
        () -> {
          try {
            scan(folder, scan, new Storage.Protection(this), 0);
            if (duplicates) compare(scan);
            else {
              scan.files.sort(Comparator.comparingLong((Storage.Item i) -> i.size).reversed());
              for (Storage.Item i : scan.files) scan.matches.add(new Match(i, null));
            }
            handler.post(
                () -> {
                  busy = false;
                  boolean userCancelled = scan.cancelled.get();
                  progress.dismiss();
                  if (userCancelled || stopped || isFinishing()) return;
                  if (!unlocked) toast("Unlock and run the review again");
                  else reviewScan(scan, duplicates);
                });
          } catch (Exception e) {
            handler.post(
                () -> {
                  busy = false;
                  progress.dismiss();
                  if (unlocked && !stopped && !isFinishing())
                    message(
                        "Scan ended",
                        e instanceof EraseCore.Cancelled
                            ? "Cancelled. Nothing was selected or deleted."
                            : e.getMessage() == null
                                ? "Cannot read this location"
                                : e.getMessage());
                });
          }
        });
  }

  /** Collects files. Only the chosen folder has to be readable; problems below it are counted. */
  private void scan(File folder, Scan scan, Storage.Protection protection, int depth)
      throws Exception {
    if (scan.cancelled.get()) throw new EraseCore.Cancelled();
    if (depth > 48) return;
    if (depth == 0) {
      folder = folder.getCanonicalFile();
      // The top of internal storage can never be erased, but it can be looked through.
      File top = Environment.getExternalStorageDirectory().getCanonicalFile();
      if (!folder.equals(top) && protection.covers(folder.getPath()))
        throw new IOException("This folder is protected, so it is not scanned.");
    }
    File[] children = folder.listFiles();
    if (children == null) {
      if (depth == 0)
        throw new IOException(
            folder.exists()
                ? "Cannot read this folder. Check shared-storage permission."
                : "There is no folder at " + folder.getPath());
      scan.unreadable++;
      return;
    }
    for (File f : children) {
      if (scan.cancelled.get()) throw new EraseCore.Cancelled();
      if (scan.files.size() >= Scan.MOST) {
        scan.cutShort = true;
        return;
      }
      try {
        if (!f.getAbsolutePath().equals(f.getCanonicalPath()) || protection.covers(f.getPath()))
          continue;
        if (f.isDirectory()) scan(f, scan, protection, depth + 1);
        else if (f.isFile() && f.length() >= scan.smallest)
          scan.files.add(Storage.fileItem(this, f));
      } catch (EraseCore.Cancelled e) {
        throw e;
      } catch (Exception e) {
        scan.unreadable++;
      }
    }
  }

  /** Finds files with the same size and the same SHA-256, and keeps the first of each set. */
  private void compare(Scan scan) throws Exception {
    Map<Long, List<Storage.Item>> sizes = new HashMap<>();
    for (Storage.Item i : scan.files)
      sizes.computeIfAbsent(i.size, k -> new ArrayList<>()).add(i);
    Map<String, List<Storage.Item>> hashes = new HashMap<>();
    byte[] buf = new byte[131072];
    for (List<Storage.Item> same : sizes.values())
      if (same.size() > 1)
        for (Storage.Item i : same) {
          if (scan.cancelled.get()) throw new EraseCore.Cancelled();
          try {
            hashes.computeIfAbsent(hash(i, buf, scan), k -> new ArrayList<>()).add(i);
          } catch (EraseCore.Cancelled e) {
            throw e;
          } catch (Exception e) {
            scan.unreadable++; // Changed or closed to us part-way, so it cannot be called a copy.
          }
        }
    List<List<Storage.Item>> groups = new ArrayList<>();
    for (List<Storage.Item> group : hashes.values())
      if (group.size() > 1) {
        group.sort(Comparator.comparing(i -> i.ref));
        groups.add(group);
      }
    groups.sort(Comparator.comparing(g -> g.get(0).ref));
    for (List<Storage.Item> group : groups)
      for (int n = 1; n < group.size(); n++)
        scan.matches.add(new Match(group.get(n), group.get(0)));
  }

  private String hash(Storage.Item i, byte[] buf, Scan scan) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    try (Storage.Access access = new Storage.Access(this, i, false)) {
      long at = 0;
      while (at < i.size) {
        if (scan.cancelled.get()) throw new EraseCore.Cancelled();
        int got = access.read(buf, 0, (int) Math.min(buf.length, i.size - at), at);
        if (got <= 0) throw new IOException("File changed during duplicate scan");
        digest.update(buf, 0, got);
        at += got;
      }
    }
    return i.size
        + ":"
        + android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP);
  }

  private void reviewScan(Scan scan, boolean duplicates) {
    List<Match> results = scan.matches;
    String left =
        (scan.unreadable > 0
                ? "\n\n"
                    + (scan.unreadable == 1
                        ? "1 file or folder"
                        : scan.unreadable + " files or folders")
                    + " could not be read or changed during the scan, and were left out."
                : "")
            + (scan.cutShort
                ? String.format(
                    Locale.UK,
                    "\n\nThe scan stopped at %,d files, so some were not looked at. Choose a"
                        + " smaller folder to check the rest.",
                    Scan.MOST)
                : "");
    if (results.isEmpty()) {
      message(
          duplicates ? "No duplicates found" : "No large files found",
          (duplicates
                  ? "No two files here have the same contents. Protected folders were skipped."
                  : "No file here is 25 MiB or larger. Protected folders were skipped.")
              + left);
      return;
    }
    int count = Math.min(200, results.size());
    String[] labels = new String[count];
    boolean[] checked = new boolean[count];
    for (int n = 0; n < count; n++) {
      Match m = results.get(n);
      labels[n] =
          m.item.ref + "\n" + size(m.item.size) + (m.kept == null ? "" : "\nStays: " + m.kept.ref);
    }
    String heading = duplicates ? "Duplicate copies" : "Files of 25 MiB or more";
    AlertDialog dlg =
        dialog(
                results.size() > count
                    ? heading
                        + String.format(Locale.UK, " · first %d of %,d", count, results.size())
                    : heading + " · " + count)
            .setMultiChoiceItems(labels, checked, (a, n, yes) -> checked[n] = yes)
            .setPositiveButton(
                "Add selected",
                (a, b) -> {
                  for (int n = 0; n < count; n++) {
                    Storage.Item i = results.get(n).item;
                    if (checked[n] && !selected(i.ref) && !select(i)) break;
                  }
                  go("erase");
                })
            .setNeutralButton("About results", null)
            .setNegativeButton("Cancel", null)
            .create();
    // Set after showing, so that reading the explanation does not close the results.
    dlg.setOnShowListener(
        v ->
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(
                    w ->
                        message(
                            "About these results",
                            (duplicates
                                    ? "Each file listed has the same size and SHA-256 as the one"
                                        + " shown after “Stays”. That copy is not in the list, so"
                                        + " it cannot be ticked here. Check both paths before"
                                        + " choosing."
                                    : "Largest first. Nothing was deleted.")
                                + left)));
    dlg.show();
  }

  private void protect(File folder) {
    try {
      File f = Storage.trueCase(folder.getCanonicalFile());
      if (!f.isDirectory()) throw new IOException("Choose an existing folder");
      File top = Environment.getExternalStorageDirectory().getCanonicalFile();
      if (Storage.within(top.getPath(), f.getPath()) || f.getPath().matches("/storage/[^/]+"))
        dialog("Protect everything on this storage?")
            .setMessage(
                "This is the whole of "
                    + f.getPath()
                    + ". Nothing on it could be erased until you remove the protection.")
            .setPositiveButton("Protect it all", (a, b) -> addProtected(f))
            .setNegativeButton("Cancel", null)
            .show();
      else addProtected(f);
    } catch (Exception e) {
      toast("Choose an existing local folder");
    }
  }

  private void addProtected(File f) {
    JSONArray list = state.array("protected");
    for (int i = 0; i < list.length(); i++)
      if (Storage.within(f.getPath(), list.optString(i))) {
        toast("That folder is already protected");
        return;
      }
    list.put(f.getPath());
    if (!saveSetting("protected", list)) return;
    int dropped = 0;
    for (Iterator<Storage.Item> it = selected.values().iterator(); it.hasNext(); )
      if (Storage.within(it.next().ref, f.getPath())) {
        it.remove();
        dropped++;
      }
    toast(
        "“"
            + f.getName()
            + "” is protected"
            + (dropped > 0 ? ". " + dropped + " selected items inside it were taken out." : ""));
    go("protected");
  }

  private void protectedScreen() {
    caption("GUARD IMPORTANT LOCATIONS");
    title(
        "Protected folders",
        "These locations are excluded from erasure and folder scans. Android system and private app"
            + " locations are protected automatically.");
    button(
        body,
        "Choose a folder to protect",
        true,
        () -> {
          boolean allowed = Storage.broad(this);
          browse(
              browser != null && browser.isDirectory()
                  ? browser
                  : Environment.getExternalStorageDirectory(),
              "all");
          if (allowed) toast("Open the folder, then tap Protect at the top of the list");
        });
    button(
        body,
        "Type a folder path",
        false,
        () -> {
          if (!Storage.broad(this)) {
            message(
                "Storage access needed",
                "Enable optional shared-storage browsing first, then enter a local folder path.");
            return;
          }
          EditText path = input("Full local folder path", false);
          path.setText(Environment.getExternalStorageDirectory().getAbsolutePath() + "/");
          path.setSelection(path.getText().length());
          dialog("Protect folder")
              .setView(path)
              .setPositiveButton("Protect", (a, b) -> protect(new File(path.getText().toString())))
              .setNegativeButton("Cancel", null)
              .show();
        });
    JSONArray list = state.array("protected");
    for (int n = 0; n < list.length(); n++) {
      final int index = n;
      action(
          "lock",
          new File(list.optString(n)).getName(),
          list.optString(n),
          () ->
              dialog("Remove folder protection?")
                  .setMessage(
                      "The folder can then be selected for erasure. Removing protection does not"
                          + " delete anything.")
                  .setPositiveButton(
                      "Remove protection",
                      (a, b) -> {
                        JSONArray out = new JSONArray();
                        for (int i = 0; i < list.length(); i++)
                          if (i != index) out.put(list.optString(i));
                        saveSetting("protected", out);
                        render();
                      })
                  .setNegativeButton("Keep protected", null)
                  .show());
    }
    if (list.length() == 0)
      notice(
          "No custom protected folders",
          "Use this for important work, family photos or backup locations. Protection applies when"
              + " IShred can resolve a local path.");
  }

  private void presetsScreen() {
    caption("REPEATABLE · ALWAYS REVIEWED");
    title(
        "Saved presets",
        "Presets store selection references and settings, never file contents. Each use requires a"
            + " fresh review and confirmation.");
    button(
        body,
        "Save current selection as preset",
        true,
        () -> {
          if (selected.isEmpty()) {
            toast("Select files or folders in Erase first");
            return;
          }
          EditText name = input("Preset name", false);
          dialog("Save preset")
              .setView(name)
              .setPositiveButton(
                  "Save",
                  (a, b) -> {
                    String label = name.getText().toString().trim();
                    if (label.isEmpty()) {
                      toast("Enter a name");
                      return;
                    }
                    if (state.array("presets").length() >= 20) {
                      toast("Preset limit reached: 20");
                      return;
                    }
                    JSONArray refs = new JSONArray();
                    for (String ref : selected.keySet()) refs.put(ref);
                    String chosenMethod = method;
                    boolean chosenVerify = verify;
                    worker.execute(
                        () -> {
                          boolean saved = true;
                          try {
                            state.savePreset(label, chosenMethod, chosenVerify, refs);
                          } catch (Exception e) {
                            saved = false;
                          }
                          final boolean done = saved;
                          handler.post(
                              () -> {
                                toast(done ? "Preset saved" : "Could not save preset");
                                if (route.equals("presets")) render();
                              });
                        });
                  })
              .setNegativeButton("Cancel", null)
              .show();
        });
    JSONArray presets = state.array("presets");
    for (int n = 0; n < presets.length(); n++) {
      final int index = n;
      JSONObject p = presets.optJSONObject(n);
      if (p == null) continue;
      action(
          "check",
          p.optString("name"),
          Patterns.resolve(p.optString("method", "random")).name,
          () ->
              dialog(p.optString("name"))
                  .setItems(
                      new String[] {"Load for review", "Delete preset"},
                      (a, choice) -> {
                        if (choice == 1) {
                          try {
                            state.deletePreset(index);
                          } catch (IllegalStateException e) {
                            message(
                                "Could not delete the preset",
                                "Check that the phone has free storage and try again.");
                          }
                          tidyAccess();
                          render();
                        } else loadPreset(p);
                      })
                  .show());
    }
    if (presets.length() == 0)
      notice(
          "No saved presets",
          "Select a folder in Erase, then return here to save its location and method. Nothing is"
              + " scheduled for deletion.");
    toggle(
        "Weekly review reminder",
        "A local reminder only. No automatic deletion. Reopen IShred after restarting your phone to"
            + " restore reminders.",
        "reminders",
        false);
  }

  private void loadPreset(JSONObject p) {
    worker.execute(
        () -> {
          JSONArray refs = state.presetRefs(p);
          Found found = refs == null ? new Found() : find(refs);
          handler.post(
              () -> {
                if (!unlocked || stopped || isFinishing()) {
                  toast("Unlock and load the preset again");
                  return;
                }
                if (found.items.isEmpty()) {
                  message(
                      "Nothing to load",
                      "None of the places in this preset are there now. A folder that IShred has"
                          + " emptied is deleted too, and the preset will work again once a folder"
                          + " with the same name and place is back. Nothing was deleted.");
                  return;
                }
                selected.clear();
                for (Storage.Item i : found.items) select(i);
                method = p.optString("method", "random");
                verify = p.optBoolean("verify", true);
                go("erase");
                if (found.missing > 0)
                  message(
                      "Some places were left out",
                      (found.missing == 1 ? "1 place" : found.missing + " places")
                          + " in this preset could not be found. The rest are ready to review.");
              });
        });
  }

  private void contacts() {
    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != 0
        || checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != 0) {
      dialog("Optional contacts access")
          .setMessage(
              "Contacts deletion needs Android contacts permission. It removes provider records,"
                  + " not physical-flash remnants. Synced contacts may also be removed from their"
                  + " linked account by Android sync.")
          .setPositiveButton(
              "Continue",
              (a, b) ->
                  requestPermissions(
                      new String[] {
                        Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS
                      },
                      ASK_CONTACTS))
          .setNegativeButton("Cancel", null)
          .show();
      return;
    }
    worker.execute(
        () -> {
          List<String> names = new ArrayList<>();
          List<Set<Long>> records = new ArrayList<>();
          try (Cursor cursor =
              getContentResolver()
                  .query(
                      ContactsContract.Contacts.CONTENT_URI,
                      new String[] {
                        ContactsContract.Contacts._ID,
                        ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
                      },
                      null,
                      null,
                      ContactsContract.Contacts.DISPLAY_NAME_PRIMARY + " ASC")) {
            if (cursor != null)
              while (cursor.moveToNext() && names.size() < 500) {
                names.add(cursor.getString(1) == null ? "Unnamed contact" : cursor.getString(1));
                records.add(recordsOf(cursor.getLong(0)));
              }
            handler.post(
                () -> {
                  if (!unlocked || stopped || isFinishing()) return;
                  if (names.isEmpty()) {
                    message("No contacts", "There are no contacts on this phone.");
                    return;
                  }
                  boolean[] checked = new boolean[names.size()];
                  dialog("Select contacts · up to 500 shown")
                      .setMultiChoiceItems(
                          names.toArray(new String[0]), checked, (a, n, yes) -> checked[n] = yes)
                      .setPositiveButton(
                          "Review",
                          (a, b) -> {
                            List<Set<Long>> chosen = new ArrayList<>();
                            for (int n = 0; n < names.size(); n++)
                              if (checked[n]) chosen.add(records.get(n));
                            if (chosen.isEmpty()) return;
                            EditText confirm = input("Type DELETE CONTACTS", false);
                            dialog(
                                    chosen.size() == 1
                                        ? "Delete 1 contact?"
                                        : "Delete " + chosen.size() + " contacts?")
                                .setMessage(
                                    "This deletes Android contact records. It does not overwrite"
                                        + " the contacts database. Linked accounts may sync the"
                                        + " deletion. No eraser app with the same access can"
                                        + " guarantee removal of physical database remnants.")
                                .setView(confirm)
                                .setPositiveButton(
                                    "Delete",
                                    (x, y) -> {
                                      if (!confirm
                                          .getText()
                                          .toString()
                                          .trim()
                                          .equals("DELETE CONTACTS")) {
                                        toast("Confirmation did not match");
                                        return;
                                      }
                                      deleteContacts(chosen);
                                    })
                                .setNegativeButton("Cancel", null)
                                .show();
                          })
                      .setNegativeButton("Cancel", null)
                      .show();
                });
          } catch (Exception e) {
            handler.post(
                () ->
                    message(
                        "Contacts unavailable", "Check contacts permission in Android Settings."));
          }
        });
  }

  /** The stored records that make up one contact. These keep their numbers; contacts do not. */
  private Set<Long> recordsOf(long contact) {
    Set<Long> records = new HashSet<>();
    try (Cursor cursor =
        getContentResolver()
            .query(
                ContactsContract.RawContacts.CONTENT_URI,
                new String[] {ContactsContract.RawContacts._ID},
                ContactsContract.RawContacts.CONTACT_ID
                    + "=? AND "
                    + ContactsContract.RawContacts.DELETED
                    + "=0",
                new String[] {String.valueOf(contact)},
                null)) {
      while (cursor != null && cursor.moveToNext()) records.add(cursor.getLong(0));
    }
    return records;
  }

  /** The contact that a record belongs to now, or -1 if it has gone. */
  private long contactOf(long record) {
    try (Cursor cursor =
        getContentResolver()
            .query(
                ContactsContract.RawContacts.CONTENT_URI,
                new String[] {ContactsContract.RawContacts.CONTACT_ID},
                ContactsContract.RawContacts._ID
                    + "=? AND "
                    + ContactsContract.RawContacts.DELETED
                    + "=0",
                new String[] {String.valueOf(record)},
                null)) {
      return cursor != null && cursor.moveToFirst() && !cursor.isNull(0) ? cursor.getLong(0) : -1;
    }
  }

  /**
   * Deletes each contact only if it is still made of exactly the records that were listed. A sync
   * can join two people into one contact, and deleting that would remove both.
   */
  private void deleteContacts(List<Set<Long>> chosen) {
    worker.execute(
        () -> {
          int done = 0, issues = 0, changed = 0;
          for (Set<Long> records : chosen)
            try {
              long contact = records.isEmpty() ? -1 : contactOf(records.iterator().next());
              if (contact < 0 || !recordsOf(contact).equals(records)) changed++;
              else if (getContentResolver()
                      .delete(
                          ContentUris.withAppendedId(
                              ContactsContract.Contacts.CONTENT_URI, contact),
                          null,
                          null)
                  > 0) done++;
              else issues++;
            } catch (Exception e) {
              issues++;
            }
          final int d = done, f = issues, m = changed;
          Runnable report =
              () ->
                  message(
                      "Contacts operation finished",
                      d
                          + (d == 1 ? " contact removed. " : " contacts removed. ")
                          + f
                          + " could not be removed."
                          + (m > 0
                              ? " "
                                  + m
                                  + " had changed since you chose them, so they were left alone."
                              : "")
                          + " This was provider deletion, without physical-byte overwrite.");
          handler.post(
              () -> {
                if (unlocked) report.run();
                else afterAuth.add(report);
              });
        });
  }

  private void reportsScreen() {
    caption("TRANSPARENT OPERATION RECORDS");
    title("Erasure reports", "Encrypted locally. Export only when you choose.");
    JSONArray reports = state.reports();
    if (reports.length() == 0)
      notice(
          "No saved reports yet",
          "Completed sessions appear here when history is enabled. Reports describe what actually"
              + " happened and any limits or failures.");
    for (int n = 0; n < reports.length(); n++) {
      JSONObject entry = reports.optJSONObject(n);
      if (entry == null) continue;
      action(
          "reports",
          entry.optString("status", "Operation"),
          Reports.date(entry.optLong("finished")) + " · " + entry.optInt("completed") + " completed",
          () -> openReport(entry.optString("id")));
    }
    if (reports.length() > 0)
      button(
          body,
          "Clear report history",
          false,
          () ->
              dialog("Clear history?")
                  .setMessage(
                      "Remove IShred’s encrypted operation records. Export any records you want to"
                          + " keep first. Exported copies are unaffected.")
                  .setPositiveButton(
                      "Clear history",
                      (a, b) -> {
                        try {
                          state.clearReports();
                        } catch (IllegalStateException e) {
                          message(
                              "Could not clear the history",
                              "Check that the phone has free storage and try again.");
                        }
                        render();
                      })
                  .setNegativeButton("Cancel", null)
                  .show());
  }

  private void openReport(String id) {
    worker.execute(
        () -> {
          JSONObject report = state.report(id);
          handler.post(
              () -> {
                if (report != null) reportDetail(report);
                else if (unlocked)
                  message(
                      "Report unavailable",
                      "This saved report could not be opened. It may have been damaged.");
              });
        });
  }

  /** Checks and lays out the report in the background, because one can hold thousands of items. */
  private void reportDetail(JSONObject report) {
    worker.execute(
        () -> {
          String summary = Reports.summary(report, Reports.SCREEN_ITEMS);
          handler.post(
              () -> {
                if (!unlocked || stopped || isFinishing() || isDestroyed()) return;
                TextView t = text(summary, 13, ink, false);
                t.setTextIsSelectable(true);
                t.setPadding(d(22), d(12), d(22), d(12));
                ScrollView s = new ScrollView(this);
                s.addView(t);
                dialog("Operation record")
                    .setView(s)
                    .setPositiveButton("Export PDF", (a, b) -> export(report, true))
                    .setNeutralButton("Export signed JSON", (a, b) -> export(report, false))
                    .setNegativeButton("Close", null)
                    .show();
              });
        });
  }

  private void export(JSONObject report, boolean pdf) {
    exportReport = report;
    exportPdf = pdf;
    // Android may close the app while its own save screen is open.
    PrivateState store = state;
    KEEPER.execute(
        () -> {
          try {
            store.saveRecord("export", report);
          } catch (Exception ignored) {
          }
        });
    Intent i =
        new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(pdf ? "application/pdf" : "application/json")
            .putExtra(
                Intent.EXTRA_TITLE,
                "IShred_Report_"
                    + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.UK)
                        .format(new Date())
                    + (pdf ? ".pdf" : ".json"));
    try {
      startActivityForResult(i, EXPORT);
    } catch (Exception e) {
      toast("No document destination is available");
    }
  }

  private void writeExport(Uri uri) {
    JSONObject held = exportReport;
    boolean pdf = exportPdf;
    exportReport = null;
    keptExport = null;
    worker.execute(
        () -> {
          JSONObject report = held != null ? held : state.record("export");
          boolean written = false;
          if (report != null)
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
              if (out == null) throw new IOException("No writable destination");
              if (pdf) Reports.pdf(report, out);
              else out.write(report.toString(2).getBytes("UTF-8"));
              written = true;
            } catch (Exception ignored) {
            }
          state.deleteRecord("export");
          if (!written)
            try {
              // Do not leave an empty or half-written report behind.
              DocumentsContract.deleteDocument(getContentResolver(), uri);
            } catch (Exception ignored) {
            }
          final boolean done = written;
          handler.post(
              () -> {
                if (done) toast("Report exported");
                else
                  message(
                      "Export failed",
                      report == null
                          ? "IShred was closed before the report was saved. Open it in Reports and"
                              + " export it again."
                          : "The report could not be written. Choose another destination.");
              });
        });
  }

  private void settingsScreen() {
    caption("MAKE IT YOURS");
    title("Settings", "Privacy, appearance and thoughtful defaults.");
    section("Appearance");
    String[] themeIds = {"system", "dark", "amoled", "light"},
        themeNames = {"Follow system", "Dark graphite", "AMOLED black", "Light"};
    int theme = Math.max(0, Arrays.asList(themeIds).indexOf(state.s("theme", "system")));
    action(
        "media",
        "Colour theme",
        themeNames[theme],
        () ->
            choice(
                "Colour theme",
                themeNames,
                theme,
                n -> {
                  saveSetting("theme", themeIds[n]);
                  render();
                }));
    String[] layoutIds = {"cards", "compact", "detailed"},
        layoutNames = {"Comfortable cards", "Compact list", "Detailed file view"};
    int layout = Math.max(0, Arrays.asList(layoutIds).indexOf(state.s("layout", "cards")));
    action(
        "file",
        "Screen layout",
        layoutNames[layout],
        () ->
            choice(
                "Screen layout",
                layoutNames,
                layout,
                n -> {
                  saveSetting("layout", layoutIds[n]);
                  render();
                }));
    toggle(
        "Animations", "Subtle motion that respects Android’s animation settings.", "motion", true);
    toggle(
        "Show hidden files",
        "Include dot-prefixed files and folders in the browser.",
        "hidden",
        false);
    toggle(
        "Image thumbnail previews",
        "Decode previews in memory only. No image copies or thumbnail cache are stored by IShred.",
        "previews",
        false);
    section("App protection");
    action(
        "lock",
        state.b("lock", false) ? "App lock enabled" : "Enable optional app lock",
        state.b("lock", false)
            ? "Change password, locking or disable"
            : "Password or PIN; biometrics optional",
        () -> {
          if (!state.b("lock", false)) setupLock();
          else
            dialog("App lock")
                .setItems(
                    new String[] {"Change password / PIN", "Disable app lock", "Lock now"},
                    (a, n) -> {
                      if (n == 0) confirmOwner("Change password / PIN", this::setupLock);
                      else if (n == 1) confirmOwner("Disable app lock", this::disableLock);
                      else {
                        unlocked = false;
                        render();
                      }
                    })
                .show();
        });
    if (state.b("lock", false)) {
      toggle(
          "Allow biometrics",
          "Use Android’s biometric prompt as an alternative to your password/PIN.",
          "biometric",
          false);
      long[] lockIds = {0, 30, 60, 300};
      String[] lockNames = {"Immediately", "30 seconds", "1 minute", "5 minutes"};
      int lockAt = 0;
      for (int n = 0; n < lockIds.length; n++)
        if (lockIds[n] == state.l("lockSeconds", 0)) lockAt = n;
      final int lockChoice = lockAt;
      action(
          "lock",
          "Automatic lock",
          lockAt == 0 ? "When leaving IShred" : lockNames[lockAt] + " after leaving IShred",
          () ->
              choice(
                  "Lock after leaving IShred",
                  lockNames,
                  lockChoice,
                  n -> {
                    saveSetting("lockSeconds", (int) lockIds[n]);
                    render();
                  }));
    }
    toggle(
        "Hide screenshots & app previews",
        "Block screenshots and obscure the recent-app preview. This also limits screen-sharing"
            + " visibility.",
        "screenPrivacy",
        true);
    section("Erasure defaults");
    action(
        "shield",
        "Default method",
        Patterns.resolve(state.s("defaultMethod", "random")).name,
        () -> methodMenu(true));
    toggle(
        "Read-back verification",
        "The usual choice for new selections. Not a guarantee about hidden flash storage.",
        "verify",
        true);
    int reserveAt = Math.max(0, Arrays.asList(1L, 2L, 4L, 8L).indexOf(state.l("reserveGiB", 2)));
    action(
        "storage",
        "Reserved free space",
        state.l("reserveGiB", 2) + " GiB",
        () ->
            choice(
                "Free-space overwrite reserve",
                new String[] {"1 GiB", "2 GiB", "4 GiB", "8 GiB"},
                reserveAt,
                n -> {
                  saveSetting("reserveGiB", new int[] {1, 2, 4, 8}[n]);
                  render();
                }));
    section("Report privacy");
    toggle(
        "Save encrypted report history",
        "Keep up to 100 local records within an 8 MiB history budget. Turn off to retain the latest"
            + " result only in memory.",
        "history",
        true);
    toggle(
        "Include names & paths in future reports",
        "Off by default. Detailed reports can expose sensitive filenames when exported.",
        "detailedReports",
        false);
    toggle(
        "Weekly review reminder",
        "Local notification; deletion always requires a review. Reopen IShred after reboot to"
            + " restore it.",
        "reminders",
        false);
    action(
        "shield",
        "Permissions",
        "Review optional access in Android Settings",
        () ->
            startActivity(
                new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))));
    action("info", "Help & privacy policy", "Available completely offline", () -> go("help"));
    String version = Reports.appVersion(this);
    section("About");
    action(
        "check",
        "Check for a newer version",
        "You have version " + version,
        () ->
            dialog("Check for a newer version")
                .setMessage(
                    "You have IShred "
                        + version
                        + ".\n\nIShred never goes online, so it cannot check by itself. This opens"
                        + " the IShred page on TorusApps.com in your browser, which shows the newest"
                        + " version.\n\nIf it is newer, download it there and install it over this one."
                        + " Do not uninstall first: that removes your settings and reports.")
                .setPositiveButton("Open IShred page", (a, b) -> openLink(SITE))
                .setNegativeButton("Cancel", null)
                .show());
    action("grid", "More apps", "All Jonathan Jackson's apps on torusapps.com", () -> openLink(TORUS));
    action("globe", "Website", "torusapps.com/ishred", () -> openLink(SITE));
    action("lock", "Privacy policy", "torusapps.com/privacy", () -> openLink(PRIVACY));
    action("file", "Email", EMAIL, () -> email());
    action("file", "Open source (GPL-3.0)", "View source and licence", () -> openLink(SOURCE));
    action(
        "shield",
        "About IShred",
        "Version " + version + " · Android 10+ · © Jonathan Jackson",
        () ->
            message(
                "IShred " + version,
                "Privacy by design.\n"
                    + "Developed by Jonathan Jackson ©\n"
                    + "IShred by Jonathan Jackson – torusapps.com. Free software under GPL-3.0.\n\n"
                    + "No internet permission. No ads, analytics, account system or online licence"
                    + " checks. No media vault or recovery-code storage. Original files are"
                    + " processed in place.\n\n"
                    + "Encrypted settings and report metadata use AES-256-GCM with Android Keystore"
                    + " protection. Hardware backing depends on the device.\n\n"
                    + "This independently written app does not use Protectstar branding,"
                    + " proprietary algorithms or third-party certification."));
  }

  /** Tests switch the opening screen off so it does not cover what they tap. */
  static boolean openingOff = false;
  static final String SITE = "https://torusapps.com/ishred/";
  static final String TORUS = "https://torusapps.com/";
  static final String PRIVACY = "https://torusapps.com/privacy/";
  static final String EMAIL = "hello@torusapps.com";
  static final String SOURCE = "https://github.com/CustomGPTer/ishred";

  private void email() {
    try {
      startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + EMAIL)));
    } catch (Exception e) {
      toast("No email app found. Write to " + EMAIL);
    }
  }

  private void openLink(String url) {
    try {
      startActivity(
          new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
    } catch (Exception e) {
      toast("No web browser is available on this phone");
    }
  }

  private void helpScreen() {
    caption("KNOW WHAT HAPPENED");
    title("Help & privacy", "Everything here is available offline.");
    notice("Limits shared by equivalent apps", Storage.limitations());
    String[][] help = {
      {
        "Choose files",
        "Use Select files or Select folder to grant access only to items you choose. Optional"
            + " shared-storage access enables the built-in browser. Selections refer to original"
            + " files; no content is imported or stored. Android only lets apps read files picked"
            + " from some of its lists, such as Recent or Images. With storage access on, IShred"
            + " can overwrite those too."
      },
      {
        "Overwrite and delete",
        "Overwrite attempts to replace accessible file bytes before deleting the directory entry."
            + " If overwriting fails, IShred does not silently fall back to deleting that item. A"
            + " partially overwritten file may be unusable. Before deletion, each item is renamed to"
            + " random letters where Android allows it, so its old name is harder to recover."
            + " Folders chosen in IShred's browser are deleted once empty. Folders chosen through"
            + " Android's picker are emptied but kept."
      },
      {
        "Methods and pass counts",
        "One random pass is the default best-effort choice. Fixed-byte and multi-pass options are"
            + " available. Extra passes increase time, battery use and storage writes; they do not"
            + " bypass flash wear levelling or grant extra Android access. IShred does not claim"
            + " certified military sanitisation."
      },
      {
        "Read-back verification",
        "After each pass the file is flushed, read again from start to end, and compared with what"
            + " was written. A match confirms what Android's file system returns, which for small"
            + " files can come from the phone's memory. It cannot inspect remapped flash cells,"
            + " backups or other apps’ private copies."
      },
      {
        "Free-space overwrite",
        "Writes fresh random temporary data on the chosen volume, then removes its own working"
            + " files. It leaves the configured space margin and stops on low battery or excessive"
            + " heat. Android may prevent access to some free space. Physical coverage cannot be"
            + " verified. If Android ends it early, IShred removes the leftover data the next time"
            + " it opens."
      },
      {
        "Protected folders",
        "Custom local paths and their descendants are excluded. System/private app paths are"
            + " blocked. Local Android document URIs are resolved for the same protection checks"
            + " where possible. When custom protected folders exist, unresolved document locations"
            + " are blocked. Protection does not control another app."
      },
      {
        "Duplicates and large files",
        "Duplicates match by size and SHA-256. One copy in each set stays and is shown beside the"
            + " others, but cannot be ticked. Nothing is selected automatically. Large-file review"
            + " shows files of at least 25 MiB. Scan results are held in memory only."
      },
      {
        "Messaging media",
        "WhatsApp and Telegram tools browse accessible local attachments. They do not erase private"
            + " chat databases, recipients’ copies or remote backups. Other eraser apps with the"
            + " same access face the same restriction."
      },
      {
        "Contacts and clipboard",
        "Contacts removal is a separate provider operation, not database-byte overwrite. Android"
            + " may sync a contact deletion to connected accounts. A contact that changed after you"
            + " chose it is left alone. Clipboard clearing affects the"
            + " current system clipboard, not keyboard histories or copies held elsewhere."
      },
      {
        "App lock",
        "Optional password/PIN with biometric access when enabled. Lock immediately on leaving or"
            + " after a chosen delay. The current password is needed to change or remove the lock."
            + " Repeated incorrect passwords cause delays. No recovery codes"
            + " are stored. If you forget the password and cannot use biometrics, resetting app"
            + " storage removes IShred settings and reports, not original files."
      },
      {
        "Report history and export",
        "Report metadata is encrypted locally. Names and paths are excluded by default. History"
            + " keeps up to 100 records within an 8 MiB budget. Oversized entry details are"
            + " summarised in saved history. Export the complete latest report before starting"
            + " another session or closing IShred. Export PDF or signed JSON directly to your"
            + " chosen destination. A self-signed local record documents an operation; it is not"
            + " independent certification. Exported reports can be read by whoever has access to"
            + " their destination."
      },
      {
        "Stopping and interruption",
        "Stop requests are checked during processing. Too much heat, or a battery below 15% without"
            + " power, ends the session. Completed writes cannot be undone. The current file may be"
            + " partly overwritten. IShred never resumes deletion automatically"
            + " after a process restart; review remaining files yourself."
      },
      {
        "Presets and reminders",
        "Presets save references and settings, never file contents. A preset is re-read and must be"
            + " reviewed and confirmed before erasing. Places that have gone are left out. Weekly reminders only invite a review; they"
            + " never erase files. Android controls notification delivery."
      },
      {
        "Privacy policy",
        "IShred has no internet permission, advertisements, analytics, tracking or online accounts."
            + " It processes files locally in their existing locations. It retains only encrypted"
            + " settings, optional selection presets and operation-report metadata. No media or"
            + " file copies are retained. Free-space processing creates temporary random data and"
            + " removes it afterwards. Optional contacts permission is used only for selected"
            + " contact deletion. Android’s file picker and any destination you choose operate"
            + " under their own policies. Device/app backups are disabled for IShred."
      },
      {
        "Preparing a phone for handover",
        "Back up data you want to keep, review linked accounts and external storage, and use the"
            + " device manufacturer’s factory-reset instructions. A normal app cannot issue a"
            + " hardware-level whole-device purge or verify the manufacturer’s implementation."
            + " IShred does not automatically reset your phone."
      }
    };
    for (String[] h : help) action("info", h[0], "Read explanation", () -> message(h[0], h[1]));
  }

  private void disableLock() {
    try {
      state.disableLock();
      render();
      toast("App lock switched off");
    } catch (IllegalStateException error) {
      message(
          "Could not disable lock",
          "Check free storage and try again. The current lock remains enabled in memory.");
    }
  }

  /** Asks for the current PIN or password before the lock itself is changed. */
  private void confirmOwner(String title, Runnable allowed) {
    long wait = state.retryWait();
    if (wait > 0) {
      toast("Try again in " + (wait / 1000 + 1) + " seconds");
      return;
    }
    LinearLayout box = col();
    box.setPadding(d(22), d(8), d(22), 0);
    EditText current = input("Current PIN or password", true);
    add(box, current, -2);
    dialog(title)
        .setView(box)
        .setPositiveButton(
            "Continue",
            (a, b) -> {
              char[] value = current.getText().toString().toCharArray();
              current.setText("");
              if (value.length == 0) return;
              locksmith.execute(
                  () -> {
                    boolean ok = check(value);
                    handler.post(
                        () -> {
                          if (ok) state.rightTry();
                          else state.wrongTry();
                          if (!unlocked || stopped || isFinishing()) return;
                          if (ok) allowed.run();
                          else toast("PIN or password did not match");
                        });
                  });
            })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private boolean check(char[] value) {
    try {
      return state.checkPassword(value);
    } catch (Exception e) {
      return false;
    } finally {
      Arrays.fill(value, '\0');
    }
  }

  private void setupLock() {
    LinearLayout box = col();
    box.setPadding(d(22), d(8), d(22), 0);
    EditText one = input("New PIN or password", true), two = input("Repeat PIN or password", true);
    add(box, one, -2);
    Space gap = new Space(this);
    add(box, gap, 12);
    add(box, two, -2);
    AlertDialog dlg =
        dialog("Set app lock")
            .setMessage(
                "Use at least 6 digits for a PIN or 10 characters for a password. There is no"
                    + " recovery-code feature. Keep your credential safe.")
            .setView(box)
            .setPositiveButton("Enable lock", null)
            .setNegativeButton("Cancel", null)
            .create();
    dlg.setOnShowListener(
        v ->
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    w -> {
                      String p = one.getText().toString(), repeat = two.getText().toString();
                      boolean pin = p.matches("[0-9]{6,}");
                      if (!p.equals(repeat) || (!pin && p.length() < 10) || p.length() > 256) {
                        toast("Match both entries: 6+ digits or 10+ characters");
                        return;
                      }
                      dlg.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                      dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                      dlg.setCancelable(false);
                      char[] chars = p.toCharArray();
                      one.setText("");
                      two.setText("");
                      locksmith.execute(
                          () -> {
                            try {
                              state.setPassword(chars);
                              handler.post(
                                  () -> {
                                    dlg.dismiss();
                                    if (stopped || isFinishing()) {
                                      unlocked = false;
                                      return;
                                    }
                                    unlocked = true;
                                    render();
                                    toast("App lock enabled");
                                  });
                            } catch (Exception e) {
                              handler.post(
                                  () -> {
                                    dlg.dismiss();
                                    message(
                                        "Lock setup failed",
                                        "Could not securely save the app credential.");
                                  });
                            } finally {
                              Arrays.fill(chars, '\0');
                            }
                          });
                    }));
    dlg.show();
  }

  private void lockScreen() {
    body = col();
    body.setGravity(Gravity.CENTER);
    body.setPadding(d(30), d(24), d(30), d(24));
    ScrollView s = new ScrollView(this);
    s.setFillViewport(true);
    s.addView(body);
    root.addView(s, new LinearLayout.LayoutParams(-1, -1));
    Design.Shield shield = new Design.Shield(this, state.b("motion", true));
    LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(d(160), d(160));
    hp.gravity = Gravity.CENTER;
    body.addView(shield, hp);
    TextView heading = text("Welcome back.", 30, ink, true);
    heading.setGravity(Gravity.CENTER);
    add(body, heading, -2);
    gap(12);
    TextView sub = text("Unlock your private workspace.", 14, muted, false);
    sub.setGravity(Gravity.CENTER);
    add(body, sub, -2);
    gap(28);
    EditText pass = input("PIN or password", true);
    add(body, pass, -2);
    gap(16);
    button(body, authBusy ? "Checking…" : "Unlock IShred", true, () -> authenticate(pass));
    if (state.b("biometric", false))
      button(body, "Unlock with biometrics", false, () -> biometrics());
    gap(12);
    TextView forgot = text("Forgotten your credential?", 12, muted, false);
    forgot.setGravity(Gravity.CENTER);
    forgot.setPadding(0, d(16), 0, d(16));
    forgot.setOnClickListener(
        v ->
            message(
                "Lock recovery",
                "No recovery codes are stored. Try biometrics if enabled. Otherwise use Android"
                    + " Settings → Apps → IShred → Storage → Clear data. This removes IShred"
                    + " settings and reports, not original media or files."));
    add(body, forgot, -2);
    pass.setOnEditorActionListener(
        (v, a, event) -> {
          authenticate(pass);
          return true;
        });
  }

  private void authenticate(EditText pass) {
    if (authBusy) return;
    long wait = state.retryWait();
    if (wait > 0) {
      toast("Try again in " + (wait / 1000 + 1) + " seconds");
      return;
    }
    char[] value = pass.getText().toString().toCharArray();
    if (value.length == 0) return;
    pass.setText("");
    authBusy = true;
    if (!unlocked) render();
    locksmith.execute(
        () -> {
          boolean success = check(value);
          handler.post(
              () -> {
                authBusy = false;
                if (success) state.rightTry();
                else state.wrongTry();
                if (stopped) {
                  if (!unlocked) render();
                  return;
                }
                if (success) unlockDone();
                else {
                  if (!unlocked) render();
                  toast("PIN or password did not match");
                }
              });
        });
  }

  private void biometrics() {
    if (state.retryWait() > 0) {
      toast("Wait for the current retry delay");
      return;
    }
    try {
      if (biometricSignal != null) biometricSignal.cancel();
      biometricSignal = new CancellationSignal();
      new BiometricPrompt.Builder(this)
          .setTitle("Unlock IShred")
          .setSubtitle("Use your device biometrics")
          .setNegativeButton("Use PIN / password", getMainExecutor(), (a, b) -> {})
          .build()
          .authenticate(
              biometricSignal,
              getMainExecutor(),
              new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                  state.rightTry();
                  unlockDone();
                }

                @Override
                public void onAuthenticationError(int code, CharSequence error) {
                  toast(error.toString());
                }
              });
    } catch (Exception e) {
      toast("Biometrics unavailable. Use your PIN or password.");
    }
  }

  private void unlockDone() {
    if (stopped || isFinishing()) return;
    unlocked = true;
    ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
        .hideSoftInputFromWindow(root.getWindowToken(), 0);
    render();
    showInterruptedNotice();
    while (!afterAuth.isEmpty() && unlocked) afterAuth.poll().run();
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (result != RESULT_OK || data == null) return;
    if (request == EXPORT && data.getData() != null) {
      Uri uri = data.getData();
      if (!unlocked) afterAuth.add(() -> writeExport(uri));
      else writeExport(uri);
      return;
    }
    if (request == PICK_FILES || request == PICK_FOLDER) {
      List<Uri> uris = new ArrayList<>();
      if (data.getClipData() != null)
        for (int n = 0; n < data.getClipData().getItemCount(); n++)
          uris.add(data.getClipData().getItemAt(n).getUri());
      else if (data.getData() != null) uris.add(data.getData());
      int flags =
          data.getFlags()
              & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      final boolean overwrites = Patterns.resolve(method).passes() > 0;
      worker.execute(
          () -> {
            List<Storage.Item> chosen = new ArrayList<>();
            String error = null;
            int fixed = 0;
            for (Uri uri : uris)
              try {
                try {
                  getContentResolver().takePersistableUriPermission(uri, flags);
                } catch (Exception ignored) {
                }
                if (request == PICK_FOLDER) {
                  chosen.add(
                      Storage.uriItem(
                          this,
                          DocumentsContract.buildDocumentUriUsingTree(
                              uri, DocumentsContract.getTreeDocumentId(uri))));
                  continue;
                }
                Storage.Item item = pickedFile(uri);
                if (item.readOnly && overwrites) fixed++;
                else chosen.add(item);
              } catch (Exception e) {
                error = e.getMessage();
              }
            final String issue = error;
            final int readOnly = fixed;
            handler.post(
                () -> {
                  for (Storage.Item item : chosen)
                    if (!selected(item.ref) && !select(item)) break;
                  if (!route.equals("erase")) go("erase");
                  else render();
                  Runnable tell =
                      () -> {
                        if (readOnly > 0)
                          readOnlyMessage(readOnly == 1 ? "The file" : readOnly + " files");
                        else if (issue != null) message("Some items could not be selected", issue);
                      };
                  if (readOnly == 0 && issue == null) return;
                  // The app lock may have closed while the picker was open. Tell the user after it.
                  if (unlocked && !stopped) tell.run();
                  else if (!unlocked) afterAuth.add(tell);
                });
          });
    }
  }

  /**
   * With storage access, a picked file is erased through its own path, which Android always lets us
   * write to. Without it, some of Android's lists only allow reading and deleting.
   */
  private Storage.Item pickedFile(Uri uri) throws Exception {
    if (Storage.broad(this) && Storage.localProvider(uri)) {
      File path = Storage.resolvedDocumentPath(this, uri);
      if (path != null && path.isFile() && path.canWrite()) {
        if (Storage.protectedPath(this, path)) throw new IOException("This location is protected");
        return Storage.fileItem(this, path);
      }
    }
    boolean writable = !Storage.localProvider(uri) || Storage.writable(this, uri);
    Storage.Item item = Storage.uriItem(this, uri);
    item.readOnly = !writable;
    return item;
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(request, permissions, results);
    if (request == ASK_CONTACTS) {
      if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == 0
          && checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == 0) contacts();
      else
        message(
            "Contacts access not granted",
            "Both read and write contacts permissions are needed. No contacts were changed. You can"
                + " enable them later in Android Settings.");
    } else if (request == ASK_REMINDER) {
      if (Build.VERSION.SDK_INT >= 33
          && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) reminderRefused();
    } else if (request == ASK_STORAGE) {
      if (Storage.broad(this)) toast("Shared-storage browsing enabled");
      else if (!shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        message(
            "Storage access is off",
            "Android will not ask again. To use Browse files, allow Storage in Android Settings →"
                + " Apps → IShred → Permissions. Choosing single files still works.");
      else toast("Selected-file access remains available");
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    stopped = false;
    if (state != null) {
      if (state.b("lock", false)
          && backgroundAt >= 0
          && SystemClock.elapsedRealtime() - backgroundAt >= state.l("lockSeconds", 0) * 1000) {
        unlocked = false;
        render();
      }
      handler.removeCallbacks(ticker);
      handler.post(ticker);
      handler.post(this::showInterruptedNotice);
      watch();
    }
  }

  @Override
  protected void onStop() {
    super.onStop();
    stopped = true;
    backgroundAt = SystemClock.elapsedRealtime();
    generation++;
    for (Dialog dlg : new ArrayList<>(ownedDialogs)) if (dlg.isShowing()) dlg.dismiss();
    ownedDialogs.clear();
    handler.removeCallbacks(ticker);
    if (state != null && state.b("lock", false) && state.l("lockSeconds", 0) == 0) {
      unlocked = false;
    }
    if (state != null) watch();
    if (biometricSignal != null) biometricSignal.cancel();
  }

  @Override
  public void onConfigurationChanged(Configuration c) {
    super.onConfigurationChanged(c);
    render();
  }

  @Override
  public void onBackPressed() {
    if (!unlocked || state.blocked() || route.equals("welcome")) {
      moveTaskToBack(true);
      return;
    }
    if (route.equals("browser")
        && browser != null
        && !browser.equals(Environment.getExternalStorageDirectory())) {
      File parent = browser.getParentFile();
      if (parent != null && !parent.getPath().equals("/storage")) {
        browse(parent, category);
        return;
      }
    }
    if (route.equals("home")) moveTaskToBack(true);
    else if (route.equals("browser") && !selected.isEmpty()) go("erase");
    else if (Arrays.asList("settings", "help", "protected", "presets", "browser").contains(route)) {
      String to = origin.getOrDefault(route, "home");
      show(to.equals(route) || to.equals("welcome") ? "home" : to);
    } else go("home");
  }

  @Override
  protected void onDestroy() {
    generation++;
    handler.removeCallbacksAndMessages(null);
    worker.shutdownNow();
    locksmith.shutdown();
    painter.shutdownNow();
    previews.evictAll();
    super.onDestroy();
  }
}
