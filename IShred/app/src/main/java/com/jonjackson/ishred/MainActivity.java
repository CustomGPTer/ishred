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

  /** When the language was last changed here, so that the rebuilt screen stays open where it was. */
  private static final long NEVER = -1000000;

  private static long languageChangedAt = NEVER;
  private static int languageChangedPosition;

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(base);
    Str.init(base);
    Str.apply(this);
  }

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    state = PrivateState.get(this);
    method = state.s("defaultMethod", "random");
    verify = state.b("verify", true);
    boolean sameVisit =
        saved != null && SystemClock.elapsedRealtime() - languageChangedAt < 5000;
    languageChangedAt = NEVER;
    if (sameVisit) positions.put("settings", languageChangedPosition);
    unlocked = sameVisit || !state.b("lock", false);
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
                Str.t(R.string.secure_file_eraser),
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
          Str.t(R.string.previous_session_ended)
              + "\n\n"
              + Str.q(
                  R.plurals.items_had_completed,
                  journal.optInt("completed"),
                  journal.optInt("completed"));
    if (session && journal.optBoolean("freeSpace", false))
      text = Str.t(R.string.android_ended_the_free_space_overwrite);
    if (tidied > 0)
      text +=
          (text.isEmpty() ? "" : "\n\n") + Str.f(R.string.leftover_removed, size(tidied));
    if (text.isEmpty()) return;
    dialog(session ? Str.t(R.string.previous_session_interrupted) : Str.t(R.string.entry_temporary_removed))
        .setMessage(text)
        .setPositiveButton(
            Str.t(R.string.got_it),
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
    t.setLetterSpacing(Str.spacing(.18f));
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
      dialog(title).setMessage(s).setPositiveButton(Str.t(R.string.got_it), null).show();
  }

  private boolean saveSetting(String key, Object value) {
    try {
      state.put(key, value);
      return true;
    } catch (IllegalStateException e) {
      message(
          Str.t(R.string.could_not_save_settings),
          Str.t(R.string.check_that_the_phone_has_free));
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
        .setNegativeButton(Str.t(R.string.cancel), null)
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
    TextView badge = capped(Str.t(R.string.offline), 10, 1.3f, accent);
    badge.setLetterSpacing(Str.spacing(.12f));
    badge.setPadding(d(10), d(7), d(10), d(7));
    badge.setBackground(Design.surface(this, light ? 0xFFE5F6EE : 0xFF17382D, line, 12));
    header.addView(badge);
    FrameLayout settings = new FrameLayout(this);
    Design.Icon cog = new Design.Icon(this, "settings", ink);
    FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(d(23), d(23), Gravity.CENTER);
    settings.addView(cog, cp);
    header.addView(settings, new LinearLayout.LayoutParams(d(48), d(48)));
    settings.setContentDescription(Str.t(R.string.settings));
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
      button(body, Str.t(R.string.erasure_in_progress_view), true, () -> go("progress"));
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
    String[] names = {Str.t(R.string.home), Str.t(R.string.erase), Str.t(R.string.tools), Str.t(R.string.reports)},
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
      cell.setContentDescription(active ? Str.f(R.string.nav_selected, names[n]) : names[n]);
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
        state.unavailable ? Str.t(R.string.settings_could_not_be_opened) : Str.t(R.string.encrypted_settings_unavailable),
        state.unavailable
            ? Str.t(R.string.androids_key_store_did_not_answer)
            : Str.t(R.string.ishred_could_not_authenticate_its_saved));
    if (state.unavailable) {
      button(
          body,
          Str.t(R.string.try_again),
          true,
          () -> {
            PrivateState.reopen();
            finish();
            startActivity(new Intent(this, MainActivity.class));
          });
      notice(
          Str.t(R.string.your_settings_are_still_saved),
          Str.t(R.string.if_this_keeps_happening_restart_the));
    } else
      notice(
          Str.t(R.string.your_original_files_are_unaffected),
          Str.t(R.string.to_reset_ishred_use_android_settings));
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
    TextView sub = text(Str.t(R.string.privacy_by_design), 11, Design.GREEN, true);
    sub.setLetterSpacing(Str.spacing(.2f));
    sub.setGravity(Gravity.CENTER);
    sub.setPadding(0, d(16), 0, d(32));
    add(screen, sub, -2);
    TextView detail =
        text(
            Str.t(R.string.your_device_your_data_your_choice),
            15,
            0xFFB4CCC3,
            false);
    detail.setGravity(Gravity.CENTER);
    add(screen, detail, -2);
    View sp = new Space(this);
    add(screen, sp, 40);
    button(
        screen,
        Str.t(R.string.explore_ishred),
        true,
        () -> {
          saveSetting("welcomed", true);
          route = "home";
          render();
          message(
              Str.t(R.string.welcome_to_ishred),
              Str.f(R.string.choose_files_in_their_original_locations, Str.t(R.string.limitations)));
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
    caption(Str.t(R.string.private_by_design));
    LinearLayout hero = col();
    hero.setGravity(Gravity.CENTER);
    Design.Shield shield = new Design.Shield(this, state.b("motion", true));
    hero.addView(shield, new LinearLayout.LayoutParams(d(170), d(170)));
    TextView heading = text(Str.t(R.string.leave_less_behind), 31, ink, true);
    heading.setGravity(Gravity.CENTER);
    add(hero, heading, -2);
    TextView sub =
        text(
            Str.t(R.string.thoughtful_erasure_complete_control_no_accounts),
            14,
            muted,
            false);
    sub.setPadding(0, d(12), 0, d(22));
    sub.setGravity(Gravity.CENTER);
    add(hero, sub, -2);
    add(body, hero, -2);
    button(body, Str.t(R.string.choose_files_to_erase), true, () -> pickFiles("*/*"));
    LinearLayout storage = card();
    File f = Environment.getExternalStorageDirectory();
    long all = f.getTotalSpace(), free = f.getUsableSpace();
    LinearLayout values = row();
    values.addView(text(Str.t(R.string.device_storage), 14, ink, true), new LinearLayout.LayoutParams(0, -2, 1));
    values.addView(text(Str.f(R.string.free, size(free)), 12, accent, true));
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
        text(Str.f(R.string.used_of, size(Math.max(0, all - free)), size(all)), 12, muted, false),
        -2);
    action(
        "folder",
        Str.t(R.string.browse_files),
        Str.t(R.string.select_in_place_nothing_is_imported),
        () -> browse(Environment.getExternalStorageDirectory(), "all"));
    action("media", Str.t(R.string.photos_media), Str.t(R.string.review_photos_videos_and_audio), () -> mediaMenu());
    action("storage", Str.t(R.string.advanced_tools), Str.t(R.string.free_space_duplicate_review_and_more), () -> go("tools"));
    if (state.b("lock", false))
      button(
          body,
          Str.t(R.string.lock_ishred_now),
          false,
          () -> {
            unlocked = false;
            render();
          });
    gap(8);
    TextView foot = text(Str.t(R.string.offline_by_design_no_file_copies), 11, muted, false);
    foot.setGravity(Gravity.CENTER);
    add(body, foot, -2);
  }

  private static String size(long bytes) {
    if (bytes < 0) return Str.t(R.string.unknown_size);
    if (bytes < 1024) return Str.f(R.string.size_b, bytes);
    int[] units = {
      R.string.size_kib, R.string.size_mib, R.string.size_gib, R.string.size_tib
    };
    double n = bytes;
    int u = -1;
    do {
      n /= 1024;
      u++;
    } while (n >= 1024 && u < 3);
    return Str.f(units[u], String.format(Str.locale(), n >= 10 ? "%.1f" : "%.2f", n));
  }

  private long selectedBytes() {
    long n = 0;
    for (Storage.Item i : selected.values()) if (i.size > 0) n += i.size;
    return n;
  }

  private void eraseScreen() {
    caption(Str.t(R.string.select_review_erase));
    title(
        Str.t(R.string.your_selection),
        Str.t(R.string.choose_local_files_or_folders_then));
    button(body, Str.t(R.string.select_files), true, () -> pickFiles("*/*"));
    button(body, Str.t(R.string.select_a_folder), false, () -> pickFolder(PICK_FOLDER));
    action(
        "folder",
        Str.t(R.string.browse_shared_storage),
        Str.t(R.string.optional_broader_storage_permission),
        () -> browse(Environment.getExternalStorageDirectory(), "all"));
    section(Str.f(R.string.selected, selected.size()));
    if (selected.isEmpty())
      notice(
          Str.t(R.string.nothing_selected),
          Str.t(R.string.ishred_works_on_files_in_their));
    else {
      LinearLayout summary = card();
      add(summary, text(Str.f(R.string.in_selected_files, size(selectedBytes())), 18, ink, true), -2);
      add(summary, text(Str.t(R.string.folder_contents_are_counted_at_review), 12, muted, false), -2);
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
        add(body, text(
                Str.q(R.plurals.more_selected, selected.size() - max, selected.size() - max),
                13,
                muted,
                false), -2);
      button(
          body,
          Str.t(R.string.clear_selection),
          false,
          () -> {
            selected.clear();
            tidyAccess();
            render();
          });
    }
    section(Str.t(R.string.erasure_method));
    Patterns.Method m = Patterns.resolve(method);
    action("shield", Words.show(m.name), Words.show(m.description), () -> methodMenu(false));
    toggle(
        Str.t(R.string.read_back_verification),
        Str.t(R.string.read_each_file_again_after_a),
        verify,
        value -> {
          verify = value;
          return true;
        });
    if (!selected.isEmpty())
      button(body, busy ? Str.t(R.string.preparing_selection) : Str.t(R.string.review_selection), true, () -> prepare());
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
    TextView x = link(Str.t(R.string.remove), remove);
    x.setContentDescription(Str.f(R.string.remove_2, i.name));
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
              (i.directory ? Str.t(R.string.folder) : size(i.size))
                  + " · "
                  + (i.modified > 0
                      ? Reports.date(i.modified < 100000000000L ? i.modified * 1000 : i.modified)
                      : Str.t(R.string.date_unavailable)),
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
        Str.t(R.string.reminder_not_switched_on),
        Str.t(R.string.ishred_is_not_allowed_to_show));
  }

  private void methodMenu(boolean defaults) {
    List<Patterns.Method> methods = Patterns.ALL;
    String[] opts = new String[methods.size() + 2];
    for (int n = 0; n < methods.size(); n++) {
      Patterns.Method m = methods.get(n);
      opts[n] =
          Str.q(R.plurals.method_passes, m.passes(), Words.show(m.name), m.passes());
    }
    opts[methods.size()] = Str.t(R.string.custom_random_passes);
    opts[methods.size() + 1] = Str.t(R.string.design_an_explicit_pattern_sequence);
    dialog(Str.t(R.string.overwrite_method))
        .setItems(
            opts,
            (dlg, n) -> {
              if (n == methods.size() + 1) {
                EditText pattern = input("FF,00,R", false);
                dialog(Str.t(R.string.explicit_overwrite_sequence))
                    .setMessage(
                        Str.t(R.string.enter_comma_separated_passes_r_means))
                    .setView(pattern)
                    .setPositiveButton(
                        Str.t(R.string.choose),
                        (a, b) -> {
                          try {
                            String id = Patterns.parseSequence(pattern.getText().toString()).id;
                            method = id;
                            if (defaults) saveSetting("defaultMethod", id);
                            render();
                          } catch (Exception e) {
                            toast(Words.show(e.getMessage()));
                          }
                        })
                    .setNegativeButton(Str.t(R.string.cancel), null)
                    .show();
              } else if (n == methods.size()) {
                EditText passes = input("1–50", false);
                passes.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
                dialog(Str.t(R.string.custom_random_passes_2))
                    .setMessage(
                        Str.t(R.string.extra_passes_add_writes_they_do))
                    .setView(passes)
                    .setPositiveButton(
                        Str.t(R.string.choose),
                        (a, b) -> {
                          try {
                            String id =
                                Patterns.custom(Integer.parseInt(passes.getText().toString())).id;
                            method = id;
                            if (defaults) saveSetting("defaultMethod", id);
                            render();
                          } catch (Exception e) {
                            toast(Str.t(R.string.enter_a_whole_number_from_1));
                          }
                        })
                    .setNegativeButton(Str.t(R.string.cancel), null)
                    .show();
              } else {
                method = methods.get(n).id;
                if (defaults) saveSetting("defaultMethod", method);
                render();
              }
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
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
      toast(Str.t(R.string.no_local_document_picker_is_available));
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
      toast(Str.t(R.string.no_folder_picker_is_available));
    }
  }

  private boolean selected(String ref) {
    return selected.containsKey(ref);
  }

  /** Adds the item, or takes it out if it is already there. False if there is no room. */
  private boolean select(Storage.Item item) {
    if (selected.remove(item.ref) != null) return true;
    if (selected.size() >= Storage.MAX_FILES) {
      toast(Str.f(R.string.only_max_items, Str.n(Storage.MAX_FILES)));
      return false;
    }
    selected.put(item.ref, item);
    return true;
  }

  private void prepare() {
    if (busy || EraseService.isBusy()) {
      toast(
          busy
              ? Str.t(R.string.still_checking_the_last_selection)
              : Str.t(R.string.wait_until_the_erase_that_is));
      return;
    }
    if (selected.isEmpty()) {
      toast(Str.t(R.string.select_files_first));
      return;
    }
    List<Storage.Item> copy = new ArrayList<>(selected.values());
    if (Patterns.resolve(method).passes() > 0) {
      int fixed = 0;
      for (Storage.Item i : copy) if (i.readOnly) fixed++;
      if (fixed > 0) {
        readOnlyMessage(
            fixed == 1
                ? Str.t(R.string.read_only_one)
                : Str.q(R.plurals.read_only_files, fixed, fixed));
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
                      Str.t(R.string.one_file_has_an_unknown_size));
                count++;
                bytes = Math.addExact(bytes, Math.max(0, i.size));
              }
            }
            final long c = count, b = bytes;
            handler.post(
                () -> {
                  busy = false;
                  if (!unlocked || stopped || ticket != generation || isFinishing()) {
                    if (unlocked && !stopped) toast(Str.t(R.string.review_the_selection_again_when_you));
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
                      Str.t(R.string.selection_needs_attention),
                      e.getMessage() == null
                          ? Str.t(R.string.could_not_inspect_selection)
                          : Words.show(e.getMessage()));
                });
          }
        });
  }

  private void readOnlyMessage(String what) {
    if (isFinishing() || isDestroyed() || stopped) return;
    boolean allowed = Storage.broad(this);
    dialog(Str.t(R.string.read_only_from_that_list))
        .setMessage(
            what
                + "\n\n"
                + Str.t(allowed ? R.string.read_only_browse : R.string.read_only_allow))
        .setPositiveButton(
            allowed ? Str.t(R.string.browse_files) : Str.t(R.string.storage_access),
            (a, b) -> {
              if (allowed) browse(Environment.getExternalStorageDirectory(), "all");
              else broadAccess();
            })
        .setNegativeButton(Str.t(R.string.not_now), null)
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
        notes.add(Str.f(byCategory(TICKED, i.filter), i.name));
    }
    for (Storage.Item i : items)
      if (i.directory) {
        if (i.localFile()) removed++;
        else kept++;
      }
    if (any) notes.add(Str.t(R.string.chosen_folders_include_all_their_sub));
    if (removed > 0)
      notes.add(Str.q(R.plurals.note_folders_deleted, removed, removed));
    if (kept > 0)
      notes.add(Str.q(R.plurals.note_folders_kept, kept, kept));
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
                (i.directory
                        ? Str.f(R.string.folder_named, i.name)
                        : i.name + " · " + size(i.size))
                    + "\n"
                    + where);
            return t;
          }
        });
    dialog(Str.q(R.plurals.items_count, items.size(), Str.n(items.size())))
        .setView(list)
        .setPositiveButton(Str.t(R.string.back_to_review), null)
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
                    ? Str.t(R.string.scope_free_space)
                    : Str.q(R.plurals.files_count, (int) Math.min(count, Integer.MAX_VALUE), Str.n(count))
                        + " · "
                        + size(bytes))
                + "\n"
                + (job.freeSpace ? Str.t(R.string.fresh_random_temporary_data) : Words.show(m.name)),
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
      button(content, Str.t(R.string.show_every_file), false, () -> showFiles(job.items));
    }
    add(
        content,
        text(
            Str.f(R.string.this_operation_cannot_be_undone_stopping, Str.t(R.string.limitations)),
            13,
            muted,
            false),
        -2);
    CheckBox acknowledgement = new CheckBox(this);
    acknowledgement.setText(
        Str.t(R.string.i_have_reviewed_the_selection_and));
    acknowledgement.setTextColor(ink);
    acknowledgement.setTextSize(13);
    add(content, acknowledgement, -2);
    String eraseWord = Str.t(R.string.erase_word);
    EditText typed = input(Str.f(R.string.type_word, eraseWord), false);
    boolean strong = count >= 100 || bytes >= 1024L * 1024 * 1024 || job.freeSpace;
    if (strong) {
      typed.setInputType(
          android.text.InputType.TYPE_CLASS_TEXT
              | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
      add(content, typed, -2);
    }
    TextView hold = text(Str.t(R.string.hold_to_erase_1_5_seconds), 14, light ? Color.WHITE : 0xFF06261C, true);
    hold.setGravity(Gravity.CENTER);
    hold.setPadding(d(12), d(18), d(12), d(18));
    hold.setBackground(Design.shape(accent, 16, this));
    add(content, hold, -2);
    ScrollView container = new ScrollView(this);
    container.addView(content);
    AlertDialog dlg =
        dialog(Str.t(R.string.review_confirm)).setView(container).setNegativeButton(Str.t(R.string.cancel), null).create();
    final boolean[] done = {false};
    Runnable fire =
        () -> {
          if (done[0] || !dlg.isShowing() || !unlocked || stopped) return;
          if (!acknowledgement.isChecked()
              || (strong && !Words.typed(typed.getText(), R.string.erase_word, "ERASE"))) {
            toast(
                strong
                    ? Str.f(R.string.tick_and_type, eraseWord)
                    : Str.t(R.string.tick_the_acknowledgement_first));
            return;
          }
          done[0] = true;
          dlg.dismiss();
          start(job);
        };
    hold.setOnTouchListener(
        (v, event) -> {
          if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            hold.setText(Str.t(R.string.keep_holding));
            handler.postDelayed(fire, 1500);
            return true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
              || event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
              || event.getActionMasked() == MotionEvent.ACTION_UP
              || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            handler.removeCallbacks(fire);
            hold.setText(Str.t(R.string.hold_to_erase_1_5_seconds));
            return true;
          }
          if (event.getActionMasked() == MotionEvent.ACTION_MOVE
              && (event.getX() < 0
                  || event.getY() < 0
                  || event.getX() > v.getWidth()
                  || event.getY() > v.getHeight())) {
            handler.removeCallbacks(fire);
            hold.setText(Str.t(R.string.hold_to_erase_1_5_seconds));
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
        Str.t(R.string.hold_for_one_and_a_half));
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
              ? Str.t(R.string.an_operation_is_already_running)
              : Str.t(R.string.ishred_is_tidying_up_try_again));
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
      message(Str.t(R.string.stage_not_started), Str.t(R.string.keep_ishred_open_and_try_again));
    }
  }

  private void progressScreen() {
    showingRun = true;
    progressWasBusy = EraseService.isBusy();
    caption(Str.t(R.string.local_processing));
    title(
        EraseService.isBusy() ? Str.t(R.string.erasure_in_progress) : Str.t(R.string.session_finished),
        EraseService.isBusy()
            ? Str.t(R.string.you_can_leave_this_screen_processing)
            : Str.t(R.string.review_the_operation_record_for_its));
    ring = new Design.Ring(this, accent);
    add(body, ring, 250);
    progressStatus = text(Words.show(EraseService.stage), 19, ink, true);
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
          Str.t(R.string.stop_erasure),
          false,
          () ->
              dialog(Str.t(R.string.stop_erasure_2))
                  .setMessage(
                      Str.t(R.string.completed_overwrites_cannot_be_undone_the))
                  .setPositiveButton(Str.t(R.string.notice_stop), (a, b) -> EraseService.cancel = true)
                  .setNegativeButton(Str.t(R.string.continue_erasing), null)
                  .show());
    else {
      JSONObject last = EraseService.lastReport;
      if (last != null) button(body, Str.t(R.string.view_operation_report), true, () -> reportDetail(last));
      button(body, Str.t(R.string.choose_more_files), false, () -> go("erase"));
    }
    notice(
        Str.t(R.string.shared_platform_limits),
        Str.t(R.string.all_eraser_apps_with_equivalent_android));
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
    progressStatus.setText(Words.show(EraseService.stage));
    long seconds = EraseService.elapsedSeconds();
    String info =
        EraseService.counts()
            + "\n"
            + Str.f(
                R.string.written_time,
                size(EraseService.written),
                String.format(Locale.UK, "%02d:%02d", seconds / 60, seconds % 60));
    if (EraseService.passes > 0)
      info += "\n" + Str.f(R.string.pass_of, EraseService.pass, EraseService.passes);
    if (!EraseService.failure.isEmpty()) info += "\n" + Words.reason(EraseService.failure);
    progressDetail.setText(info);
  }

  private void browse(File folder, String filter) {
    if (!Storage.broad(this)) {
      dialog(Str.t(R.string.choose_storage_access))
          .setMessage(
              Str.t(R.string.use_the_android_picker_for_selected))
          .setPositiveButton(Str.t(R.string.storage_access), (a, b) -> broadAccess())
          .setNeutralButton(Str.t(R.string.choose_files), (a, b) -> pickFiles("*/*"))
          .setNegativeButton(Str.t(R.string.cancel), null)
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
        toast(Str.t(R.string.open_android_settings_special_app_access));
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
                      ? Str.t(R.string.cannot_read_this_folder_check_shared)
                      : Str.f(R.string.there_is_no_folder_on_this, folder.getName()));
            for (File f : raw) {
              if (ticket != listingTicket) return;
              try {
                files.add(Storage.fileItem(this, f));
              } catch (Exception ignored) {
                // Links and special files cannot be erased, so they are not listed.
              }
            }
          } catch (Exception e) {
            error = Words.show(e.getMessage());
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
                if (problem != null && unlocked) message(Str.t(R.string.folder_unavailable), problem);
              });
        });
  }

  private volatile int listingTicket = 0;

  private static final String[] CATEGORIES = {
    "all", "images", "camera", "video", "audio", "documents"
  };
  private static final int[] TICKED = {
    0,
    R.string.ticked_photos,
    R.string.ticked_camera,
    R.string.ticked_videos,
    R.string.ticked_audio,
    R.string.ticked_documents
  };
  private static final int[] SHOWING = {
    0,
    R.string.showing_photos,
    R.string.showing_camera,
    R.string.showing_videos,
    R.string.showing_audio,
    R.string.showing_documents
  };

  /** What the browser is limited to, or null when it shows every type of file. */
  private String filterName() {
    return Arrays.asList(CATEGORIES).indexOf(category) > 0 ? category : null;
  }

  private static int byCategory(int[] words, String name) {
    return words[Arrays.asList(CATEGORIES).indexOf(name)];
  }

  private LinearLayout fileRows;

  private void browserScreen() {
    caption(Str.t(R.string.files_stay_in_place));
    title(
        Str.t(R.string.browse_files), browser == null ? Str.t(R.string.select_a_storage_location) : browser.getAbsolutePath());
    if (browser == null) {
      button(
          body,
          Str.t(R.string.internal_shared_storage),
          true,
          () -> browse(Environment.getExternalStorageDirectory(), "all"));
      return;
    }
    LinearLayout actions = row();
    TextView up =
        link(
            Str.t(R.string.parent),
            () -> {
              File parent = browser.getParentFile();
              File primary = Environment.getExternalStorageDirectory();
              if (parent != null
                  && !browser.equals(primary)
                  && !browser.getPath().matches("/storage/[^/]+")) browse(parent, category);
              else toast(Str.t(R.string.choose_another_storage_volume_from_tools));
            });
    actions.addView(up, new LinearLayout.LayoutParams(0, -2, 1));
    actions.addView(link(Str.t(R.string.protect), () -> protect(browser)));
    actions.addView(link(Str.t(R.string.sort_filter), () -> browserOptions()));
    add(body, actions, -2);
    String filter = filterName();
    if (filter != null)
      add(
          body,
          link(
              Str.t(byCategory(SHOWING, filter)),
              () -> {
                category = "all";
                render();
              }),
          -2);
    EditText search = input(Str.t(R.string.search_this_folder), false);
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
          Str.q(R.plurals.review_selected, selected.size(), Str.n(selected.size())));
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
            Str.q(R.plurals.protected_left_out, kept, Str.n(kept)));
    } catch (Exception e) {
      toast(Str.t(R.string.cannot_select_these_files));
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
          Str.q(R.plurals.select_matching, files, Str.n(files)));
      selectAll.setVisibility(files > 0 ? View.VISIBLE : View.GONE);
    }
    if (show.isEmpty()) {
      add(
          fileRows,
          text(
              loading
                  ? Str.t(R.string.loading_this_folder)
                  : listing.isEmpty()
                      ? Str.t(R.string.this_folder_is_empty_or_android)
                      : Str.t(R.string.no_matching_items),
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
                Str.f(R.string.showing_first, Str.n(show.size())),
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
      String detail = i.directory ? Str.t(R.string.folder_tap_to_open) : size(i.size);
      if (state.s("layout", "cards").equals("detailed"))
        detail += "\n" + Reports.date(i.modified * 1000);
      add(words, text(detail, 11, muted, false), -2);
      r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
      CheckBox box = new CheckBox(this);
      box.setContentDescription(Str.f(R.string.select, i.name));
      box.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
      box.setChecked(selected(i.ref));
      r.addView(box, new LinearLayout.LayoutParams(d(48), d(48)));
      box.setOnCheckedChangeListener(
          (v, yes) -> {
            try {
              if (yes && Storage.protectedPath(this, new File(i.ref))) {
                toast(Str.t(R.string.this_folder_is_protected));
                box.setChecked(false);
                return;
              }
              if (yes == selected(i.ref)) return;
              i.filter = i.directory ? filterName() : null;
              if (!select(i)) box.setChecked(false);
              showCount();
            } catch (Exception e) {
              box.setChecked(false);
              toast(Str.t(R.string.cannot_select_this_item));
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
      Str.t(R.string.name_a_z),
      Str.t(R.string.largest_first),
      Str.t(R.string.newest_first),
      Str.t(R.string.all_file_types),
      Str.t(R.string.photos),
      Str.t(R.string.photos_and_videos),
      Str.t(R.string.videos),
      Str.t(R.string.audio),
      Str.t(R.string.documents),
      Str.t(R.string.refresh_folder)
    };
    dialog(Str.t(R.string.browse_options))
        .setItems(
            options,
            (a, n) -> {
              if (n < 3) sort = new String[] {"name", "size", "date"}[n];
              else if (n < 9) category = CATEGORIES[n - 3];
              else loadListing();
              render();
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private void mediaMenu() {
    String[] options = {
      Str.t(R.string.photos_pictures),
      Str.t(R.string.camera_files_dcim),
      Str.t(R.string.videos_movies),
      Str.t(R.string.audio_music),
      Str.t(R.string.documents),
      Str.t(R.string.downloads),
      Str.t(R.string.accessible_thumbnail_folders)
    };
    dialog(Str.t(R.string.media_categories))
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
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  /** Opens a thumbnail folder that exists, without changing the hidden-files setting. */
  private void thumbnailMenu() {
    String about =
        Str.t(R.string.android_may_recreate_thumbnails_other_apps);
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
      message(Str.t(R.string.no_thumbnail_folders), Str.f(R.string.there_are_none_that_ishred_can, about));
      return;
    }
    String[] names = new String[found.size()];
    for (int n = 0; n < names.length; n++)
      names[n] = Str.f(R.string.thumbnails, found.get(n).getParentFile().getName());
    dialog(Str.t(R.string.thumbnail_folders))
        .setItems(
            names,
            (a, n) -> {
              browse(found.get(n), "thumbnails");
              toast(about);
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private void toolsScreen() {
    caption(Str.t(R.string.more_control));
    title(Str.t(R.string.privacy_tools), Str.t(R.string.review_first_choose_precisely_erase_intentionall));
    action(
        "media",
        Str.t(R.string.media_categories),
        Str.t(R.string.photos_video_audio_documents_and_downloads),
        () -> mediaMenu());
    action(
        "folder",
        Str.t(R.string.messaging_attachments),
        Str.t(R.string.accessible_whatsapp_and_telegram_media),
        () -> messaging());
    action(
        "storage",
        Str.t(R.string.sd_cards_usb_storage),
        Str.t(R.string.browse_an_available_volume_or_use),
        () -> volumes());
    action(
        "search",
        Str.t(R.string.find_duplicate_files),
        Str.t(R.string.sha_256_comparison_shows_which_copy),
        () -> analysisMenu(true));
    action(
        "file",
        Str.t(R.string.review_large_files),
        Str.t(R.string.find_larger_files_in_a_chosen),
        () -> analysisMenu(false));
    action(
        "storage",
        Str.t(R.string.stage_free_space),
        Str.t(R.string.advanced_best_effort_tool_with_reserved),
        () -> freeSpaceMenu());
    action(
        "shield",
        Str.t(R.string.protected_folders),
        Str.t(R.string.exclude_important_locations_from_erasure),
        () -> go("protected"));
    action(
        "check", Str.t(R.string.saved_presets), Str.t(R.string.save_method_and_scope_for_another), () -> go("presets"));
    action("file", Str.t(R.string.contacts), Str.t(R.string.explicit_selection_provider_deletion_only), () -> contacts());
    action(
        "lock",
        Str.t(R.string.clear_current_clipboard),
        Str.t(R.string.does_not_erase_keyboard_history_or),
        () -> clearClipboard());
    action(
        "storage",
        Str.t(R.string.remove_leftover_temporary_data),
        Str.t(R.string.only_ishreds_own_free_space_working),
        () -> {
          if (EraseService.isBusy()) {
            toast(Str.t(R.string.wait_until_the_active_operation_ends));
            return;
          }
          worker.execute(
              () -> {
                long n = EraseService.cleanup(this);
                handler.post(
                    () ->
                        message(
                            Str.t(R.string.temporary_cleanup),
                            n < 0
                                ? Str.t(R.string.an_operation_is_running)
                                : Str.f(R.string.of_ishred_temporary_data_removed_no, size(n))));
              });
        });
    action("settings", Str.t(R.string.settings), Str.t(R.string.appearance_locking_and_privacy), () -> go("settings"));
    action("info", Str.t(R.string.help_storage_limits), Str.t(R.string.included_offline), () -> go("help"));
  }

  private void messaging() {
    String[] options = {Str.t(R.string.whatsapp_media), Str.t(R.string.telegram_media), Str.t(R.string.choose_a_local_attachment_folder)};
    dialog(Str.t(R.string.messaging_attachments))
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
                    Str.t(R.string.choose_accessible_media),
                    Str.t(R.string.use_select_folder_to_choose_a));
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
                    Str.t(R.string.folder_not_found),
                    Str.t(R.string.choose_the_locally_accessible_media_folder));
                return;
              }
              browse(folder, "all");
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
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
      options[n] = n == 0 ? Str.t(R.string.internal_shared_storage) : roots.get(n).getAbsolutePath();
    options[options.length - 1] = Str.t(R.string.choose_sd_usb_folder_with_android);
    dialog(Str.t(R.string.storage_volumes))
        .setItems(
            options,
            (a, n) -> {
              if (n == roots.size()) pickFolder(PICK_FOLDER);
              else browse(roots.get(n), "all");
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private void freeSpaceMenu() {
    if (EraseService.isBusy()) {
      toast(Str.t(R.string.an_operation_is_running));
      return;
    }
    List<File> available = new ArrayList<>();
    for (File f : getExternalFilesDirs(null)) if (f != null) available.add(f);
    if (available.isEmpty()) {
      message(Str.t(R.string.no_writable_volume), Str.t(R.string.android_has_not_exposed_a_suitable));
      return;
    }
    String[] names = new String[available.size()];
    for (int n = 0; n < names.length; n++)
      names[n] =
          available.get(n).getAbsolutePath().split("/Android/")[0]
              + " · "
              + Str.f(R.string.free, size(available.get(n).getUsableSpace()));
    dialog(Str.t(R.string.scope_free_space))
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
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private void messageFreeSpace(EraseService.Job job, File f) {
    dialog(Str.t(R.string.before_free_space_overwrite))
        .setMessage(
            Str.f(R.string.ishred_will_write_fresh_random_temporary, size(job.reserve)))
        .setPositiveButton(
            Str.t(R.string.review), (a, b) -> confirm(job, 0, Math.max(0, f.getUsableSpace() - job.reserve)))
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private void clearClipboard() {
    dialog(Str.t(R.string.clear_current_clipboard_2))
        .setMessage(
            Str.t(R.string.clear_androids_current_clipboard_item_other))
        .setPositiveButton(
            Str.t(R.string.clear_clipboard),
            (a, b) -> {
              ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                  .clearPrimaryClip();
              toast(Str.t(R.string.current_clipboard_cleared));
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private void analysisMenu(boolean duplicates) {
    if (!Storage.broad(this)) {
      message(
          Str.t(R.string.shared_storage_access_needed),
          Str.t(R.string.enable_optional_shared_storage_browsing_to));
      return;
    }
    if (busy) {
      toast(Str.t(R.string.a_scan_is_already_running));
      return;
    }
    EditText path = input(Str.t(R.string.folder_path), false);
    path.setText(
        (browser == null
                ? new File(Environment.getExternalStorageDirectory(), "Download")
                : browser)
            .getAbsolutePath());
    dialog(duplicates ? Str.t(R.string.find_duplicates) : Str.t(R.string.find_large_files))
        .setMessage(
            Str.t(duplicates ? R.string.scan_about_duplicates : R.string.scan_about_large))
        .setView(path)
        .setPositiveButton(
            Str.t(R.string.scan), (a, b) -> scanFiles(new File(path.getText().toString()), duplicates))
        .setNegativeButton(Str.t(R.string.cancel), null)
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
    progress.setTitle(duplicates ? Str.t(R.string.comparing_files) : Str.t(R.string.reviewing_file_sizes));
    progress.setMessage(Str.t(R.string.reading_local_files_nothing_is_copied));
    progress.setIndeterminate(true);
    progress.setButton(
        DialogInterface.BUTTON_NEGATIVE, Str.t(R.string.cancel), (a, b) -> scan.cancelled.set(true));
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
                  if (!unlocked) toast(Str.t(R.string.unlock_and_run_the_review_again));
                  else reviewScan(scan, duplicates);
                });
          } catch (Exception e) {
            handler.post(
                () -> {
                  busy = false;
                  progress.dismiss();
                  if (unlocked && !stopped && !isFinishing())
                    message(
                        Str.t(R.string.scan_ended),
                        e instanceof EraseCore.Cancelled
                            ? Str.t(R.string.cancelled_nothing_was_selected_or_deleted)
                            : e.getMessage() == null
                                ? Str.t(R.string.cannot_read_this_location)
                                : Words.show(e.getMessage()));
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
        throw new IOException(Str.t(R.string.this_folder_is_protected_so_it));
    }
    File[] children = folder.listFiles();
    if (children == null) {
      if (depth == 0)
        throw new IOException(
            folder.exists()
                ? Str.t(R.string.cannot_read_this_folder_check_shared)
                : Str.f(R.string.there_is_no_folder_at, folder.getPath()));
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
                ? "\n\n" + Str.q(R.plurals.scan_unreadable, scan.unreadable, scan.unreadable)
                : "")
            + (scan.cutShort
                ? "\n\n" + Str.f(R.string.scan_cut_short, Str.n(Scan.MOST))
                : "");
    if (results.isEmpty()) {
      message(
          duplicates ? Str.t(R.string.no_duplicates_found) : Str.t(R.string.no_large_files_found),
          (duplicates
                  ? Str.t(R.string.no_two_files_here_have_the)
                  : Str.t(R.string.no_file_here_is_25_mib))
              + left);
      return;
    }
    int count = Math.min(200, results.size());
    String[] labels = new String[count];
    boolean[] checked = new boolean[count];
    for (int n = 0; n < count; n++) {
      Match m = results.get(n);
      labels[n] =
          m.item.ref + "\n" + size(m.item.size) + (m.kept == null ? "" : "\n" + Str.f(R.string.stays, m.kept.ref));
    }
    String heading = duplicates ? Str.t(R.string.duplicate_copies) : Str.t(R.string.files_of_25_mib_or_more);
    AlertDialog dlg =
        dialog(
                results.size() > count
                    ? Str.f(R.string.first_of, heading, count, Str.n(results.size()))
                    : heading + " · " + count)
            .setMultiChoiceItems(labels, checked, (a, n, yes) -> checked[n] = yes)
            .setPositiveButton(
                Str.t(R.string.add_selected),
                (a, b) -> {
                  for (int n = 0; n < count; n++) {
                    Storage.Item i = results.get(n).item;
                    if (checked[n] && !selected(i.ref) && !select(i)) break;
                  }
                  go("erase");
                })
            .setNeutralButton(Str.t(R.string.about_results), null)
            .setNegativeButton(Str.t(R.string.cancel), null)
            .create();
    // Set after showing, so that reading the explanation does not close the results.
    dlg.setOnShowListener(
        v ->
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(
                    w ->
                        message(
                            Str.t(R.string.about_these_results),
                            (duplicates
                                    ? Str.t(R.string.each_file_listed_has_the_same)
                                    : Str.t(R.string.largest_first_nothing_was_deleted))
                                + left)));
    dlg.show();
  }

  private void protect(File folder) {
    try {
      File f = Storage.trueCase(folder.getCanonicalFile());
      if (!f.isDirectory()) throw new IOException("Choose an existing folder");
      File top = Environment.getExternalStorageDirectory().getCanonicalFile();
      if (Storage.within(top.getPath(), f.getPath()) || f.getPath().matches("/storage/[^/]+"))
        dialog(Str.t(R.string.protect_everything_on_this_storage))
            .setMessage(
                Str.f(R.string.this_is_the_whole_of_nothing, f.getPath()))
            .setPositiveButton(Str.t(R.string.protect_it_all), (a, b) -> addProtected(f))
            .setNegativeButton(Str.t(R.string.cancel), null)
            .show();
      else addProtected(f);
    } catch (Exception e) {
      toast(Str.t(R.string.choose_an_existing_local_folder));
    }
  }

  private void addProtected(File f) {
    JSONArray list = state.array("protected");
    for (int i = 0; i < list.length(); i++)
      if (Storage.within(f.getPath(), list.optString(i))) {
        toast(Str.t(R.string.that_folder_is_already_protected));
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
        dropped > 0
            ? Str.q(R.plurals.is_protected_dropped, dropped, f.getName(), dropped)
            : Str.f(R.string.is_protected, f.getName()));
    go("protected");
  }

  private void protectedScreen() {
    caption(Str.t(R.string.guard_important_locations));
    title(
        Str.t(R.string.protected_folders),
        Str.t(R.string.these_locations_are_excluded_from_erasure));
    button(
        body,
        Str.t(R.string.choose_a_folder_to_protect),
        true,
        () -> {
          boolean allowed = Storage.broad(this);
          browse(
              browser != null && browser.isDirectory()
                  ? browser
                  : Environment.getExternalStorageDirectory(),
              "all");
          if (allowed) toast(Str.t(R.string.open_the_folder_then_tap_protect));
        });
    button(
        body,
        Str.t(R.string.type_a_folder_path),
        false,
        () -> {
          if (!Storage.broad(this)) {
            message(
                Str.t(R.string.storage_access_needed),
                Str.t(R.string.enable_optional_shared_storage_browsing_first));
            return;
          }
          EditText path = input(Str.t(R.string.full_local_folder_path), false);
          path.setText(Environment.getExternalStorageDirectory().getAbsolutePath() + "/");
          path.setSelection(path.getText().length());
          dialog(Str.t(R.string.protect_folder))
              .setView(path)
              .setPositiveButton(Str.t(R.string.protect), (a, b) -> protect(new File(path.getText().toString())))
              .setNegativeButton(Str.t(R.string.cancel), null)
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
              dialog(Str.t(R.string.remove_folder_protection))
                  .setMessage(
                      Str.t(R.string.the_folder_can_then_be_selected))
                  .setPositiveButton(
                      Str.t(R.string.remove_protection),
                      (a, b) -> {
                        JSONArray out = new JSONArray();
                        for (int i = 0; i < list.length(); i++)
                          if (i != index) out.put(list.optString(i));
                        saveSetting("protected", out);
                        render();
                      })
                  .setNegativeButton(Str.t(R.string.keep_protected), null)
                  .show());
    }
    if (list.length() == 0)
      notice(
          Str.t(R.string.no_custom_protected_folders),
          Str.t(R.string.use_this_for_important_work_family));
  }

  private void presetsScreen() {
    caption(Str.t(R.string.repeatable_always_reviewed));
    title(
        Str.t(R.string.saved_presets),
        Str.t(R.string.presets_store_selection_references_and_settings));
    button(
        body,
        Str.t(R.string.save_current_selection_as_preset),
        true,
        () -> {
          if (selected.isEmpty()) {
            toast(Str.t(R.string.select_files_or_folders_in_erase));
            return;
          }
          EditText name = input(Str.t(R.string.preset_name), false);
          dialog(Str.t(R.string.save_preset))
              .setView(name)
              .setPositiveButton(
                  Str.t(R.string.save),
                  (a, b) -> {
                    String label = name.getText().toString().trim();
                    if (label.isEmpty()) {
                      toast(Str.t(R.string.enter_a_name));
                      return;
                    }
                    if (state.array("presets").length() >= 20) {
                      toast(Str.t(R.string.preset_limit_reached_20));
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
                                toast(done ? Str.t(R.string.preset_saved) : Str.t(R.string.could_not_save_preset));
                                if (route.equals("presets")) render();
                              });
                        });
                  })
              .setNegativeButton(Str.t(R.string.cancel), null)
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
          Words.show(Patterns.resolve(p.optString("method", "random")).name),
          () ->
              dialog(p.optString("name"))
                  .setItems(
                      new String[] {Str.t(R.string.load_for_review), Str.t(R.string.delete_preset)},
                      (a, choice) -> {
                        if (choice == 1) {
                          try {
                            state.deletePreset(index);
                          } catch (IllegalStateException e) {
                            message(
                                Str.t(R.string.could_not_delete_the_preset),
                                Str.t(R.string.check_that_the_phone_has_free_2));
                          }
                          tidyAccess();
                          render();
                        } else loadPreset(p);
                      })
                  .show());
    }
    if (presets.length() == 0)
      notice(
          Str.t(R.string.no_saved_presets),
          Str.t(R.string.select_a_folder_in_erase_then));
    toggle(
        Str.t(R.string.weekly_review_reminder),
        Str.t(R.string.a_local_reminder_only_no_automatic),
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
                  toast(Str.t(R.string.unlock_and_load_the_preset_again));
                  return;
                }
                if (found.items.isEmpty()) {
                  message(
                      Str.t(R.string.nothing_to_load),
                      Str.t(R.string.none_of_the_places_in_this));
                  return;
                }
                selected.clear();
                for (Storage.Item i : found.items) select(i);
                method = p.optString("method", "random");
                verify = p.optBoolean("verify", true);
                go("erase");
                if (found.missing > 0)
                  message(
                      Str.t(R.string.some_places_were_left_out),
                      Str.q(R.plurals.places_missing, found.missing, found.missing));
              });
        });
  }

  private void contacts() {
    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != 0
        || checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != 0) {
      dialog(Str.t(R.string.optional_contacts_access))
          .setMessage(
              Str.t(R.string.contacts_deletion_needs_android_contacts_permiss))
          .setPositiveButton(
              Str.t(R.string.continue_on),
              (a, b) ->
                  requestPermissions(
                      new String[] {
                        Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS
                      },
                      ASK_CONTACTS))
          .setNegativeButton(Str.t(R.string.cancel), null)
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
                names.add(cursor.getString(1) == null ? Str.t(R.string.unnamed_contact) : cursor.getString(1));
                records.add(recordsOf(cursor.getLong(0)));
              }
            handler.post(
                () -> {
                  if (!unlocked || stopped || isFinishing()) return;
                  if (names.isEmpty()) {
                    message(Str.t(R.string.no_contacts), Str.t(R.string.there_are_no_contacts_on_this));
                    return;
                  }
                  boolean[] checked = new boolean[names.size()];
                  dialog(Str.t(R.string.select_contacts_up_to_500_shown))
                      .setMultiChoiceItems(
                          names.toArray(new String[0]), checked, (a, n, yes) -> checked[n] = yes)
                      .setPositiveButton(
                          Str.t(R.string.review),
                          (a, b) -> {
                            List<Set<Long>> chosen = new ArrayList<>();
                            for (int n = 0; n < names.size(); n++)
                              if (checked[n]) chosen.add(records.get(n));
                            if (chosen.isEmpty()) return;
                            String word = Str.t(R.string.delete_contacts_word);
                              EditText confirm = input(Str.f(R.string.type_word, word), false);
                            dialog(
                                    Str.q(
                                      R.plurals.delete_contacts_title,
                                      chosen.size(),
                                      chosen.size()))
                                .setMessage(
                                    Str.t(R.string.this_deletes_android_contact_records_it))
                                .setView(confirm)
                                .setPositiveButton(
                                    Str.t(R.string.delete),
                                    (x, y) -> {
                                      if (!Words.typed(
                                            confirm.getText(),
                                            R.string.delete_contacts_word,
                                            "DELETE CONTACTS")) {
                                        toast(Str.t(R.string.confirmation_did_not_match));
                                        return;
                                      }
                                      deleteContacts(chosen);
                                    })
                                .setNegativeButton(Str.t(R.string.cancel), null)
                                .show();
                          })
                      .setNegativeButton(Str.t(R.string.cancel), null)
                      .show();
                });
          } catch (Exception e) {
            handler.post(
                () ->
                    message(
                        Str.t(R.string.contacts_unavailable), Str.t(R.string.check_contacts_permission_in_android_settings)));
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
                      Str.t(R.string.contacts_operation_finished),
                      contactsResult(d, f, m));
          handler.post(
              () -> {
                if (unlocked) report.run();
                else afterAuth.add(report);
              });
        });
  }

  private static String contactsResult(int done, int issues, int changed) {
    String text =
        Words.join(
            Str.q(R.plurals.contacts_removed, done, done),
            Str.q(R.plurals.contacts_failed, issues, issues));
    if (changed > 0) text = Words.join(text, Str.q(R.plurals.contacts_changed, changed, changed));
    return Words.join(text, Str.t(R.string.contacts_provider_only));
  }

  private void reportsScreen() {
    caption(Str.t(R.string.transparent_operation_records));
    title(Str.t(R.string.erasure_reports), Str.t(R.string.encrypted_locally_export_only_when_you));
    JSONArray reports = state.reports();
    if (reports.length() == 0)
      notice(
          Str.t(R.string.no_saved_reports_yet),
          Str.t(R.string.completed_sessions_appear_here_when_history));
    for (int n = 0; n < reports.length(); n++) {
      JSONObject entry = reports.optJSONObject(n);
      if (entry == null) continue;
      action(
          "reports",
          Words.show(entry.optString("status", "Operation")),
          Reports.date(entry.optLong("finished")) + " · " + Str.q(
                  R.plurals.count_completed, entry.optInt("completed"), entry.optInt("completed")),
          () -> openReport(entry.optString("id")));
    }
    if (reports.length() > 0)
      button(
          body,
          Str.t(R.string.clear_report_history),
          false,
          () ->
              dialog(Str.t(R.string.clear_history))
                  .setMessage(
                      Str.t(R.string.remove_ishreds_encrypted_operation_records_expor))
                  .setPositiveButton(
                      Str.t(R.string.clear_history_2),
                      (a, b) -> {
                        try {
                          state.clearReports();
                        } catch (IllegalStateException e) {
                          message(
                              Str.t(R.string.could_not_clear_the_history),
                              Str.t(R.string.check_that_the_phone_has_free_2));
                        }
                        render();
                      })
                  .setNegativeButton(Str.t(R.string.cancel), null)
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
                      Str.t(R.string.report_unavailable),
                      Str.t(R.string.this_saved_report_could_not_be));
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
                dialog(Str.t(R.string.operation_record))
                    .setView(s)
                    .setPositiveButton(Str.t(R.string.export_pdf), (a, b) -> export(report, true))
                    .setNeutralButton(Str.t(R.string.export_signed_json), (a, b) -> export(report, false))
                    .setNegativeButton(Str.t(R.string.close), null)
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
      toast(Str.t(R.string.no_document_destination_is_available));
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
                if (done) toast(Str.t(R.string.report_exported));
                else
                  message(
                      Str.t(R.string.export_failed),
                      report == null
                          ? Str.t(R.string.ishred_was_closed_before_the_report)
                          : Str.t(R.string.the_report_could_not_be_written));
              });
        });
  }

  private void settingsScreen() {
    caption(Str.t(R.string.make_it_yours));
    title(Str.t(R.string.settings), Str.t(R.string.privacy_appearance_and_thoughtful_defaults));
    section(Str.t(R.string.appearance));
    String[] themeIds = {"system", "dark", "amoled", "light"},
        themeNames = {Str.t(R.string.follow_system), Str.t(R.string.dark_graphite), Str.t(R.string.amoled_black), Str.t(R.string.light)};
    int theme = Math.max(0, Arrays.asList(themeIds).indexOf(state.s("theme", "system")));
    action(
        "media",
        Str.t(R.string.colour_theme),
        themeNames[theme],
        () ->
            choice(
                Str.t(R.string.colour_theme),
                themeNames,
                theme,
                n -> {
                  saveSetting("theme", themeIds[n]);
                  render();
                }));
    String[] layoutIds = {"cards", "compact", "detailed"},
        layoutNames = {Str.t(R.string.comfortable_cards), Str.t(R.string.compact_list), Str.t(R.string.detailed_file_view)};
    int layout = Math.max(0, Arrays.asList(layoutIds).indexOf(state.s("layout", "cards")));
    action(
        "file",
        Str.t(R.string.screen_layout),
        layoutNames[layout],
        () ->
            choice(
                Str.t(R.string.screen_layout),
                layoutNames,
                layout,
                n -> {
                  saveSetting("layout", layoutIds[n]);
                  render();
                }));
    String language = Str.language();
    action(
        "globe",
        Str.t(R.string.language),
        Str.name(language),
        () -> {
          String[] names = new String[Str.LANGUAGES.length + 1];
          names[0] = Str.name("");
          for (int n = 1; n < names.length; n++) names[n] = Str.name(Str.LANGUAGES[n - 1]);
          choice(
              Str.t(R.string.language),
              names,
              Arrays.asList(Str.LANGUAGES).indexOf(language) + 1,
              n -> setLanguage(n == 0 ? "" : Str.LANGUAGES[n - 1]));
        });
    toggle(
        Str.t(R.string.animations), Str.t(R.string.subtle_motion_that_respects_androids_animation), "motion", true);
    toggle(
        Str.t(R.string.show_hidden_files),
        Str.t(R.string.include_dot_prefixed_files_and_folders),
        "hidden",
        false);
    toggle(
        Str.t(R.string.image_thumbnail_previews),
        Str.t(R.string.decode_previews_in_memory_only_no),
        "previews",
        false);
    section(Str.t(R.string.app_protection));
    action(
        "lock",
        state.b("lock", false) ? Str.t(R.string.app_lock_enabled) : Str.t(R.string.enable_optional_app_lock),
        state.b("lock", false)
            ? Str.t(R.string.change_password_locking_or_disable)
            : Str.t(R.string.password_or_pin_biometrics_optional),
        () -> {
          if (!state.b("lock", false)) setupLock();
          else
            dialog(Str.t(R.string.app_lock))
                .setItems(
                    new String[] {Str.t(R.string.change_password_pin), Str.t(R.string.disable_app_lock), Str.t(R.string.lock_now)},
                    (a, n) -> {
                      if (n == 0) confirmOwner(Str.t(R.string.change_password_pin), this::setupLock);
                      else if (n == 1) confirmOwner(Str.t(R.string.disable_app_lock), this::disableLock);
                      else {
                        unlocked = false;
                        render();
                      }
                    })
                .show();
        });
    if (state.b("lock", false)) {
      toggle(
          Str.t(R.string.allow_biometrics),
          Str.t(R.string.use_androids_biometric_prompt_as_an),
          "biometric",
          false);
      long[] lockIds = {0, 30, 60, 300};
      String[] lockNames = {Str.t(R.string.immediately), Str.t(R.string.t_30_seconds), Str.t(R.string.t_1_minute), Str.t(R.string.t_5_minutes)};
      int lockAt = 0;
      for (int n = 0; n < lockIds.length; n++)
        if (lockIds[n] == state.l("lockSeconds", 0)) lockAt = n;
      final int lockChoice = lockAt;
      action(
          "lock",
          Str.t(R.string.automatic_lock),
          Str.t(
              new int[] {
                R.string.when_leaving_ishred,
                R.string.lock_after_30,
                R.string.lock_after_60,
                R.string.lock_after_300
              }[lockAt]),
          () ->
              choice(
                  Str.t(R.string.lock_after_leaving_ishred),
                  lockNames,
                  lockChoice,
                  n -> {
                    saveSetting("lockSeconds", (int) lockIds[n]);
                    render();
                  }));
    }
    toggle(
        Str.t(R.string.hide_screenshots_app_previews),
        Str.t(R.string.block_screenshots_and_obscure_the_recent),
        "screenPrivacy",
        true);
    section(Str.t(R.string.erasure_defaults));
    action(
        "shield",
        Str.t(R.string.default_method),
        Words.show(Patterns.resolve(state.s("defaultMethod", "random")).name),
        () -> methodMenu(true));
    toggle(
        Str.t(R.string.read_back_verification),
        Str.t(R.string.the_usual_choice_for_new_selections),
        "verify",
        true);
    int reserveAt = Math.max(0, Arrays.asList(1L, 2L, 4L, 8L).indexOf(state.l("reserveGiB", 2)));
    action(
        "storage",
        Str.t(R.string.reserved_free_space),
        Str.f(R.string.size_gib, state.l("reserveGiB", 2)),
        () ->
            choice(
                Str.t(R.string.free_space_overwrite_reserve),
                new String[] {
                  Str.f(R.string.size_gib, 1),
                  Str.f(R.string.size_gib, 2),
                  Str.f(R.string.size_gib, 4),
                  Str.f(R.string.size_gib, 8)
                },
                reserveAt,
                n -> {
                  saveSetting("reserveGiB", new int[] {1, 2, 4, 8}[n]);
                  render();
                }));
    section(Str.t(R.string.report_privacy));
    toggle(
        Str.t(R.string.save_encrypted_report_history),
        Str.t(R.string.keep_up_to_100_local_records),
        "history",
        true);
    toggle(
        Str.t(R.string.include_names_paths_in_future_reports),
        Str.t(R.string.off_by_default_detailed_reports_can),
        "detailedReports",
        false);
    toggle(
        Str.t(R.string.weekly_review_reminder),
        Str.t(R.string.local_notification_deletion_always_requires_a),
        "reminders",
        false);
    action(
        "shield",
        Str.t(R.string.permissions),
        Str.t(R.string.review_optional_access_in_android_settings),
        () ->
            startActivity(
                new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))));
    action("info", Str.t(R.string.help_privacy_policy), Str.t(R.string.available_completely_offline), () -> go("help"));
    String version = Reports.appVersion(this);
    section(Str.t(R.string.about));
    action(
        "check",
        Str.t(R.string.check_for_a_newer_version),
        Str.f(R.string.you_have_version, version),
        () ->
            dialog(Str.t(R.string.check_for_a_newer_version))
                .setMessage(
                    Str.f(R.string.you_have_ishred_ishred_never_goes, version))
                .setPositiveButton(Str.t(R.string.open_ishred_page), (a, b) -> openLink(SITE))
                .setNegativeButton(Str.t(R.string.cancel), null)
                .show());
    action("grid", Str.t(R.string.more_apps), Str.t(R.string.all_jonathan_jacksons_apps_on_torusapps), () -> openLink(TORUS));
    action("globe", Str.t(R.string.website), "torusapps.com/ishred", () -> openLink(SITE));
    action("lock", Str.t(R.string.privacy_policy), "torusapps.com/privacy", () -> openLink(PRIVACY));
    action("file", Str.t(R.string.email), EMAIL, () -> email());
    action("file", Str.t(R.string.open_source_gpl_3_0), Str.t(R.string.view_source_and_licence), () -> openLink(SOURCE));
    action(
        "shield",
        Str.t(R.string.about_ishred),
        Str.f(R.string.version_android_10_jonathan_jackson, version),
        () ->
            message(
                Str.f(R.string.ishred, version),
                Str.t(R.string.privacy_by_design_developed_by_jonathan)));
  }

  /** Saves the choice and builds the screen again in that language, still unlocked. */
  private void setLanguage(String tag) {
    if (tag.equals(Str.language()) || !saveSetting(Str.KEY, tag)) return;
    Str.reread();
    EraseService.channels(this);
    languageChangedAt = SystemClock.elapsedRealtime();
    languageChangedPosition = scroll == null ? 0 : scroll.getScrollY();
    recreate();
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
      toast(Str.f(R.string.no_email_app_found_write_to, EMAIL));
    }
  }

  private void openLink(String url) {
    try {
      startActivity(
          new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
    } catch (Exception e) {
      toast(Str.t(R.string.no_web_browser_is_available_on));
    }
  }

  private void helpScreen() {
    caption(Str.t(R.string.know_what_happened));
    title(Str.t(R.string.help_privacy), Str.t(R.string.everything_here_is_available_offline));
    notice(Str.t(R.string.limits_shared_by_equivalent_apps), Str.t(R.string.limitations));
    String[][] help = {
      {
        Str.t(R.string.choose_files),
        Str.t(R.string.use_select_files_or_select_folder)
      },
      {
        Str.t(R.string.overwrite_and_delete),
        Str.t(R.string.overwrite_attempts_to_replace_accessible_file)
      },
      {
        Str.t(R.string.methods_and_pass_counts),
        Str.t(R.string.one_random_pass_is_the_default)
      },
      {
        Str.t(R.string.read_back_verification),
        Str.t(R.string.after_each_pass_the_file_is)
      },
      {
        Str.t(R.string.stage_free_space),
        Str.t(R.string.writes_fresh_random_temporary_data_on)
      },
      {
        Str.t(R.string.protected_folders),
        Str.t(R.string.custom_local_paths_and_their_descendants)
      },
      {
        Str.t(R.string.duplicates_and_large_files),
        Str.t(R.string.duplicates_match_by_size_and_sha)
      },
      {
        Str.t(R.string.messaging_media),
        Str.t(R.string.whatsapp_and_telegram_tools_browse_accessible)
      },
      {
        Str.t(R.string.contacts_and_clipboard),
        Str.t(R.string.contacts_removal_is_a_separate_provider)
      },
      {
        Str.t(R.string.app_lock),
        Str.t(R.string.optional_password_pin_with_biometric_access)
      },
      {
        Str.t(R.string.report_history_and_export),
        Str.t(R.string.report_metadata_is_encrypted_locally_names)
      },
      {
        Str.t(R.string.stopping_and_interruption),
        Str.t(R.string.stop_requests_are_checked_during_processing)
      },
      {
        Str.t(R.string.presets_and_reminders),
        Str.t(R.string.presets_save_references_and_settings_never)
      },
      {
        Str.t(R.string.privacy_policy),
        Str.t(R.string.ishred_has_no_internet_permission_advertisements)
      },
      {
        Str.t(R.string.preparing_a_phone_for_handover),
        Str.t(R.string.back_up_data_you_want_to)
      }
    };
    for (String[] h : help) action("info", h[0], Str.t(R.string.read_explanation), () -> message(h[0], h[1]));
  }

  private void disableLock() {
    try {
      state.disableLock();
      render();
      toast(Str.t(R.string.app_lock_switched_off));
    } catch (IllegalStateException error) {
      message(
          Str.t(R.string.could_not_disable_lock),
          Str.t(R.string.check_free_storage_and_try_again));
    }
  }

  /** Asks for the current PIN or password before the lock itself is changed. */
  private void confirmOwner(String title, Runnable allowed) {
    long wait = state.retryWait();
    if (wait > 0) {
      toast(tryAgain(wait));
      return;
    }
    LinearLayout box = col();
    box.setPadding(d(22), d(8), d(22), 0);
    EditText current = input(Str.t(R.string.current_pin_or_password), true);
    add(box, current, -2);
    dialog(title)
        .setView(box)
        .setPositiveButton(
            Str.t(R.string.continue_on),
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
                          else toast(Str.t(R.string.pin_or_password_did_not_match));
                        });
                  });
            })
        .setNegativeButton(Str.t(R.string.cancel), null)
        .show();
  }

  private static String tryAgain(long wait) {
    int seconds = (int) (wait / 1000 + 1);
    return Str.q(R.plurals.try_again_seconds, seconds, seconds);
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
    EditText one = input(Str.t(R.string.new_pin_or_password), true), two = input(Str.t(R.string.repeat_pin_or_password), true);
    add(box, one, -2);
    Space gap = new Space(this);
    add(box, gap, 12);
    add(box, two, -2);
    AlertDialog dlg =
        dialog(Str.t(R.string.set_app_lock))
            .setMessage(
                Str.t(R.string.use_at_least_6_digits_for))
            .setView(box)
            .setPositiveButton(Str.t(R.string.enable_lock), null)
            .setNegativeButton(Str.t(R.string.cancel), null)
            .create();
    dlg.setOnShowListener(
        v ->
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    w -> {
                      String p = one.getText().toString(), repeat = two.getText().toString();
                      boolean pin = p.matches("[0-9]{6,}");
                      if (!p.equals(repeat) || (!pin && p.length() < 10) || p.length() > 256) {
                        toast(Str.t(R.string.match_both_entries_6_digits_or));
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
                                    toast(Str.t(R.string.app_lock_enabled));
                                  });
                            } catch (Exception e) {
                              handler.post(
                                  () -> {
                                    dlg.dismiss();
                                    message(
                                        Str.t(R.string.lock_setup_failed),
                                        Str.t(R.string.could_not_securely_save_the_app));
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
    TextView heading = text(Str.t(R.string.welcome_back), 30, ink, true);
    heading.setGravity(Gravity.CENTER);
    add(body, heading, -2);
    gap(12);
    TextView sub = text(Str.t(R.string.unlock_your_private_workspace), 14, muted, false);
    sub.setGravity(Gravity.CENTER);
    add(body, sub, -2);
    gap(28);
    EditText pass = input(Str.t(R.string.pin_or_password), true);
    add(body, pass, -2);
    gap(16);
    button(body, authBusy ? Str.t(R.string.checking) : Str.t(R.string.unlock_ishred), true, () -> authenticate(pass));
    if (state.b("biometric", false))
      button(body, Str.t(R.string.unlock_with_biometrics), false, () -> biometrics());
    gap(12);
    TextView forgot = text(Str.t(R.string.forgotten_your_credential), 12, muted, false);
    forgot.setGravity(Gravity.CENTER);
    forgot.setPadding(0, d(16), 0, d(16));
    forgot.setOnClickListener(
        v ->
            message(
                Str.t(R.string.lock_recovery),
                Str.t(R.string.no_recovery_codes_are_stored_try)));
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
      toast(tryAgain(wait));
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
                  toast(Str.t(R.string.pin_or_password_did_not_match));
                }
              });
        });
  }

  private void biometrics() {
    if (state.retryWait() > 0) {
      toast(Str.t(R.string.wait_for_the_current_retry_delay));
      return;
    }
    try {
      if (biometricSignal != null) biometricSignal.cancel();
      biometricSignal = new CancellationSignal();
      new BiometricPrompt.Builder(this)
          .setTitle(Str.t(R.string.unlock_ishred))
          .setSubtitle(Str.t(R.string.use_your_device_biometrics))
          .setNegativeButton(Str.t(R.string.use_pin_password), getMainExecutor(), (a, b) -> {})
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
      toast(Str.t(R.string.biometrics_unavailable_use_your_pin_or));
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
                          readOnlyMessage(
                          readOnly == 1
                              ? Str.t(R.string.read_only_the_file)
                              : Str.q(R.plurals.read_only_files, readOnly, readOnly));
                        else if (issue != null) message(Str.t(R.string.some_items_could_not_be_selected), Words.show(issue));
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
        if (Storage.protectedPath(this, path)) throw new IOException(Str.t(R.string.storage_protected));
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
            Str.t(R.string.contacts_access_not_granted),
            Str.t(R.string.both_read_and_write_contacts_permissions));
    } else if (request == ASK_REMINDER) {
      if (Build.VERSION.SDK_INT >= 33
          && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) reminderRefused();
    } else if (request == ASK_STORAGE) {
      if (Storage.broad(this)) toast(Str.t(R.string.shared_storage_browsing_enabled));
      else if (!shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        message(
            Str.t(R.string.storage_access_is_off),
            Str.t(R.string.android_will_not_ask_again_to));
      else toast(Str.t(R.string.selected_file_access_remains_available));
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
    EraseService.channels(this);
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
