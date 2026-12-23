// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import static org.junit.Assert.*;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.*;
import android.provider.ContactsContract;
import android.provider.DocumentsContract;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.Files;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;

/**
 * One or more tests for each fault repaired in 1.0.5. The B numbers match the list in
 * docs/IShred_1.0.5_Error_Review.md. Each one checks something that went wrong in 1.0.4.
 */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = {29, 35},
    qualifiers = "w360dp-h780dp-xxhdpi",
    manifest = Config.NONE,
    application = Application.class,
    shadows = {RepairTests.AllFiles.class, RepairTests.Disk.class, RepairTests.Grants.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class RepairTests {
  static final String DOCS = "com.android.externalstorage.documents";
  Context context;
  PrivateState state;
  File root, box;

  // ------------------------------------------------------------------ set-up and helpers

  @Before
  public void setup() throws Exception {
    MainActivity.openingOff = true;
    Security.removeProvider("BC");
    Security.insertProviderAt(new org.bouncycastle.jce.provider.BouncyCastleProvider(), 1);
    Security.removeProvider("AndroidKeyStore");
    Security.addProvider(new AndroidTests.MemoryProvider());
    AndroidTests.MemoryStore.keys.clear();
    AndroidTests.MemoryStore.certs.clear();
    context = RuntimeEnvironment.getApplication();
    wipe(context.getNoBackupFilesDir());
    AndroidTests.reset();
    state = PrivateState.get(context);
    state.put("welcomed", true);
    state.put("theme", "dark");
    state.put("motion", false);
    root = Environment.getExternalStorageDirectory().getCanonicalFile();
    box = new File(root, "repair-" + UUID.randomUUID());
    assertTrue(box.mkdirs());
    Shadows.shadowOf((Application) context)
        .grantPermissions(
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            android.Manifest.permission.READ_EXTERNAL_STORAGE);
    AllFiles.allowed = true;
    idleService();
    Disk.reset();
    ShadowToast.reset();
    ShadowAlertDialog.reset();
  }

  @After
  public void clean() {
    wipe(box);
    idleService();
  }

  static void idleService() {
    EraseService.running = false;
    EraseService.cancel = false;
    EraseService.watched = false;
    EraseService.lastReport = null;
    EraseService.stage = "Ready";
    EraseService.failure = "";
    EraseService.processed = EraseService.total = EraseService.written = 0;
    EraseService.completed = EraseService.failed = EraseService.folders = 0;
    EraseService.unstage();
  }

  static void wipe(File f) {
    File[] all = f.listFiles();
    if (all != null) for (File x : all) wipe(x);
    f.delete();
  }

  static Field declared(Object o, String name) throws Exception {
    Class<?> c = o instanceof Class ? (Class<?>) o : o.getClass();
    Field f = c.getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }

  static Object get(Object o, String name) throws Exception {
    return declared(o, name).get(o instanceof Class ? null : o);
  }

  static void set(Object o, String name, Object value) throws Exception {
    declared(o, name).set(o instanceof Class ? null : o, value);
  }

  static Object call(Object o, String name, Class<?>[] types, Object... values) throws Exception {
    Method m = o.getClass().getDeclaredMethod(name, types);
    m.setAccessible(true);
    return m.invoke(o, values);
  }

  static void call(Object o, String name) throws Exception {
    call(o, name, new Class<?>[0]);
  }

  static void go(MainActivity a, String route) throws Exception {
    call(a, "go", new Class<?>[] {String.class}, route);
  }

  static MainActivity open() throws Exception {
    MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
    pump(a);
    return a;
  }

  /** Lets background work finish, then everything that it posted to the screen. */
  static void pump(MainActivity a) throws Exception {
    for (int n = 0; n < 3; n++) {
      for (String name : new String[] {"worker", "locksmith"})
        ((ExecutorService) get(a, name)).submit(() -> {}).get();
      ((ExecutorService) get(MainActivity.class, "KEEPER")).submit(() -> {}).get();
      Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
  }

  void browse(MainActivity a, File folder, String filter) throws Exception {
    call(a, "browse", new Class<?>[] {File.class, String.class}, folder, filter);
    pump(a);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Storage.Item> selection(MainActivity a) throws Exception {
    return (Map<String, Storage.Item>) get(a, "selected");
  }

  static void select(MainActivity a, Storage.Item item) throws Exception {
    call(a, "select", new Class<?>[] {Storage.Item.class}, item);
  }

  static String text(View v) {
    StringBuilder s = new StringBuilder();
    if (v instanceof TextView) s.append(((TextView) v).getText()).append('\n');
    if (v instanceof ViewGroup)
      for (int n = 0; n < ((ViewGroup) v).getChildCount(); n++)
        s.append(text(((ViewGroup) v).getChildAt(n)));
    return s.toString();
  }

  static String screen(MainActivity a) {
    return text(a.getWindow().getDecorView());
  }

  static View find(View v, String start) {
    if (v instanceof TextView && ((TextView) v).getText().toString().startsWith(start)) return v;
    if (v instanceof ViewGroup)
      for (int n = 0; n < ((ViewGroup) v).getChildCount(); n++) {
        View f = find(((ViewGroup) v).getChildAt(n), start);
        if (f != null) return f;
      }
    return null;
  }

  static View find(MainActivity a, String start) {
    View v = find(a.getWindow().getDecorView(), start);
    assertNotNull("not on screen: " + start, v);
    return v;
  }

  static View described(View v, String text) {
    if (v.getContentDescription() != null && v.getContentDescription().toString().equals(text))
      return v;
    if (v instanceof ViewGroup)
      for (int n = 0; n < ((ViewGroup) v).getChildCount(); n++) {
        View f = described(((ViewGroup) v).getChildAt(n), text);
        if (f != null) return f;
      }
    return null;
  }

  static View described(MainActivity a, String text) {
    View v = described(a.getWindow().getDecorView(), text);
    assertNotNull("not on screen: " + text, v);
    return v;
  }

  static AlertDialog dialog() {
    return ShadowAlertDialog.getLatestAlertDialog();
  }

  static String title() {
    return dialog() == null ? "" : String.valueOf(Shadows.shadowOf(dialog()).getTitle());
  }

  static String message() {
    return dialog() == null ? "" : String.valueOf(Shadows.shadowOf(dialog()).getMessage());
  }

  static String toast() {
    return String.valueOf(ShadowToast.getTextOfLatestToast());
  }

  File file(String name, int size) throws Exception {
    File f = new File(box, name);
    f.getParentFile().mkdirs();
    byte[] b = new byte[size];
    Arrays.fill(b, (byte) 0x41);
    Files.write(f.toPath(), b);
    return f;
  }

  static boolean original(File f) throws Exception {
    for (byte b : Files.readAllBytes(f.toPath())) if (b != 0x41) return false;
    return true;
  }

  EraseService service;

  JSONObject run(EraseService.Job job) throws Exception {
    service = Robolectric.buildService(EraseService.class).create().get();
    set(service, "startedElapsed", SystemClock.elapsedRealtime());
    set(service, "lastHealthCheck", -1L);
    EraseService.started = System.currentTimeMillis();
    EraseService.running = true;
    EraseService.cancel = false;
    EraseService.processed = EraseService.written = 0;
    EraseService.completed = EraseService.failed = EraseService.folders = 0;
    EraseService.failure = "";
    call(service, "execute", new Class<?>[] {EraseService.Job.class}, job);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    return Reports.payload(EraseService.lastReport);
  }

  EraseService.Job job(String method, File... files) throws Exception {
    EraseService.Job job = new EraseService.Job();
    job.method = method;
    for (File f : files) job.items.add(Storage.fileItem(context, f));
    return job;
  }

  @Implements(Environment.class)
  public static class AllFiles extends ShadowEnvironment {
    static boolean allowed;

    @Implementation(minSdk = 30)
    protected static boolean isExternalStorageManager() {
      return allowed;
    }
  }

  /** Android answers with a new list each time. The simulator hands out the one that it changes. */
  @Implements(ContentResolver.class)
  public static class Grants extends ShadowContentResolver {
    @Implementation
    @Override
    protected List<UriPermission> getPersistedUriPermissions() {
      return new ArrayList<>(super.getPersistedUriPermissions());
    }
  }

  /** File calls on the computer's own disk, able to overheat the phone or act as a memory card. */
  @Implements(android.system.Os.class)
  public static class Disk {
    static final Map<FileDescriptor, RandomAccessFile> handles = new IdentityHashMap<>();
    static final Map<FileDescriptor, File> paths = new IdentityHashMap<>();
    static final Map<String, Long> open = new HashMap<>();
    static File picked;
    static String card;
    static int writes, hotAfter;
    static long number;

    static void reset() {
      handles.clear();
      paths.clear();
      open.clear();
      picked = null;
      card = null;
      writes = 0;
      hotAfter = -1;
      number = 5000;
    }

    static android.system.StructStat stat(File f) throws Exception {
      if (!f.exists()) throw new android.system.ErrnoException("lstat", 2);
      android.system.StructStat real = AndroidTests.PosixShadow.stat(f);
      if (card == null || !f.getPath().startsWith(card)) return real;
      // Like FAT: a new number every time, except while the file is open.
      Long held = open.get(f.getPath());
      return new android.system.StructStat(
          77, held != null ? held : ++number, real.st_mode, 1, 0, 0, 0, real.st_size,
          real.st_atime, real.st_mtime, real.st_ctime, 4096, 1);
    }

    @Implementation
    public static FileDescriptor open(String path, int flags, int mode) throws Exception {
      RandomAccessFile f = new RandomAccessFile(path, "rw");
      handles.put(f.getFD(), f);
      paths.put(f.getFD(), new File(path));
      open.put(path, ++number);
      return f.getFD();
    }

    @Implementation
    public static android.system.StructStat lstat(String path) throws Exception {
      return stat(new File(path));
    }

    @Implementation
    public static android.system.StructStat fstat(FileDescriptor fd) throws Exception {
      File f = paths.get(fd);
      return stat(f == null ? picked : f);
    }

    @Implementation
    public static int pread(FileDescriptor fd, byte[] b, int o, int n, long at) throws Exception {
      RandomAccessFile f = handles.get(fd);
      f.seek(at);
      return f.read(b, o, n);
    }

    @Implementation
    public static int pwrite(FileDescriptor fd, byte[] b, int o, int n, long at) throws Exception {
      RandomAccessFile f = handles.get(fd);
      f.seek(at);
      f.write(b, o, n);
      writes++;
      if (hotAfter >= 0) ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(200));
      if (writes == hotAfter)
        Shadows.shadowOf(
                (PowerManager)
                    RuntimeEnvironment.getApplication().getSystemService(Context.POWER_SERVICE))
            .setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE);
      return n;
    }

    @Implementation
    public static long lseek(FileDescriptor fd, long at, int whence) {
      return at;
    }

    @Implementation
    public static void fsync(FileDescriptor fd) {}

    @Implementation
    public static void close(FileDescriptor fd) throws Exception {
      File f = paths.remove(fd);
      if (f != null) open.remove(f.getPath());
      RandomAccessFile handle = handles.remove(fd);
      if (handle != null) handle.close();
    }
  }

  /** Like Android 10 to 12's Recent and Images lists: can be read and deleted, never written. */
  public static class ReadOnlyList extends ContentProvider {
    static File target;

    public boolean onCreate() {
      return true;
    }

    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
      MatrixCursor c = new MatrixCursor(p);
      if (p.length == 5)
        c.addRow(
            new Object[] {
              target.getName(), target.length(), "image/jpeg", target.lastModified(), 4
            });
      return c;
    }

    public String getType(Uri u) {
      return "image/jpeg";
    }

    public Uri insert(Uri u, ContentValues v) {
      return null;
    }

    public int delete(Uri u, String s, String[] a) {
      return 0;
    }

    public int update(Uri u, ContentValues v, String s, String[] a) {
      return 0;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
      if (!"r".equals(mode)) throw new IllegalArgumentException("Media is read-only");
      return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY);
    }
  }

  static <T extends ContentProvider> T provide(T provider, String authority) {
    android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
    info.authority = authority;
    provider.attachInfo(RuntimeEnvironment.getApplication(), info);
    ShadowContentResolver.registerProviderInternal(authority, provider);
    return provider;
  }

  // ------------------------------------------------------------------ High

  @Test
  public void b01_overheatingEndsTheSessionInsteadOfDamagingEveryFile() throws Exception {
    File[] files = new File[5];
    for (int n = 0; n < 5; n++) files[n] = file("big" + n + ".bin", 131072 * 12);
    Disk.hotAfter = 3;
    JSONObject p = run(job("zero", files));
    int damaged = 0;
    for (File f : files) if (!original(f)) damaged++;
    assertEquals("only the file being written may be touched", 1, damaged);
    assertEquals("Needs attention", p.getString("status"));
    assertTrue(p.getString("reason").contains("cool"));
    assertEquals(4, p.getInt("remaining"));
    assertEquals(0, p.getInt("failed"));
    assertTrue(p.getBoolean("interrupted"));
  }

  @Test
  public void b02_readOnlyListsAreExplainedAtSelection() throws Exception {
    AllFiles.allowed = false;
    Shadows.shadowOf((Application) context)
        .denyPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
    ReadOnlyList.target = Disk.picked = file("IMG_1.jpg", 5000);
    provide(new ReadOnlyList(), "com.android.providers.media.documents");
    Uri uri = DocumentsContract.buildDocumentUri("com.android.providers.media.documents", "x:17");
    MainActivity a = open();
    pick(a, uri);
    assertEquals(0, selection(a).size());
    assertEquals(message(), "Read-only from that list", title());
    // It can still be deleted, which is all that this list allows.
    set(a, "method", "delete");
    pick(a, uri);
    assertEquals(1, selection(a).size());
    set(a, "method", "random");
    ShadowAlertDialog.reset();
    call(a, "prepare");
    pump(a);
    assertEquals("Read-only from that list", title());
    assertTrue(original(ReadOnlyList.target));
  }

  void pick(MainActivity a, Uri uri) throws Exception {
    call(
        a,
        "onActivityResult",
        new Class<?>[] {int.class, int.class, Intent.class},
        101,
        Activity.RESULT_OK,
        new Intent().setData(uri));
    pump(a);
  }

  @Test
  public void b02_withStorageAccessAPickedFileUsesItsOwnPath() throws Exception {
    File f = file("IMG_2.jpg", 50);
    MainActivity a = open();
    pick(a, DocumentsContract.buildDocumentUri(DOCS, "primary:" + box.getName() + "/IMG_2.jpg"));
    assertEquals(Collections.singleton(f.getPath()), selection(a).keySet());
  }

  @Test
  public void b03_documentsNamedByTheirOwnRootAreProtected() throws Exception {
    state.put(
        "protected", new JSONArray().put(new File(root, "Documents").getCanonicalPath()));
    Uri uri = DocumentsContract.buildDocumentUri(DOCS, "home:will.txt");
    assertEquals(
        new File(root, "Documents/will.txt").getPath(),
        Storage.resolvedDocumentPath(uri).getPath());
    try {
      Storage.checkDocumentProtection(context, uri);
      fail("Protected file accepted");
    } catch (IOException expected) {
      assertEquals("This location is protected", expected.getMessage());
    }
    // A storage name that IShred does not know cannot be checked, so it is refused as well.
    try {
      Storage.checkDocumentProtection(
          context, DocumentsContract.buildDocumentUri(DOCS, "something:will.txt"));
      fail("Unknown location accepted");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("Cannot check protected folders"));
    }
  }

  @Test
  public void b04_internalStorageCanBeScannedFromTheTop() throws Exception {
    File big = new File(box, "large.bin");
    try (RandomAccessFile r = new RandomAccessFile(big, "rw")) {
      r.setLength(30L * 1024 * 1024);
    }
    file("small.bin", 100);
    MainActivity a = open();
    scan(a, root, false);
    assertTrue(title(), title().startsWith("Files of 25 MiB or more · 1"));
    assertTrue(row(0).startsWith(big.getPath()));
    // A folder that the user protected is still not looked at, and the message says why.
    state.put("protected", new JSONArray().put(box.getPath()));
    scan(a, box, false);
    assertEquals("Scan ended", title());
    assertTrue(message().contains("protected"));
    scan(a, root, false);
    assertEquals("No large files found", title());
  }

  void scan(MainActivity a, File folder, boolean duplicates) throws Exception {
    call(a, "scanFiles", new Class<?>[] {File.class, boolean.class}, folder, duplicates);
    pump(a);
  }

  static String row(int n) {
    return dialog().getListView().getAdapter().getItem(n).toString();
  }

  // ------------------------------------------------------------------ Medium

  @Test
  public void b05_everyFileInAHugeFolderIsListedAndFound() throws Exception {
    for (int n = 0; n < 5050; n++) new File(box, String.format("IMG_%05d.jpg", n)).createNewFile();
    MainActivity a = open();
    call(a, "browse", new Class<?>[] {File.class, String.class}, box, "all");
    assertTrue("says that it is loading", screen(a).contains("Loading this folder"));
    pump(a);
    assertEquals(5050, ((List<?>) get(a, "listing")).size());
    assertTrue(screen(a).contains("Showing the first 300 of 5,050"));
    for (int n = 0; n < 5050; n += 505) {
      set(a, "query", String.format("IMG_%05d", n));
      call(a, "populateFiles");
      assertTrue(screen(a).contains(String.format("IMG_%05d.jpg", n)));
    }
    set(a, "query", "");
    call(a, "populateFiles");
    find(a, "Select all 5,050 matching files").performClick();
    assertEquals(5050, selection(a).size());
  }

  @Test
  public void b20_theReviewButtonCountsAsFilesAreTicked() throws Exception {
    file("one.txt", 3);
    file("two.txt", 3);
    MainActivity a = open();
    browse(a, box, "all");
    ((CheckBox) described(a, "Select one.txt")).setChecked(true);
    assertNotNull(find(a, "Review selection · 1 selected"));
    ((CheckBox) described(a, "Select two.txt")).setChecked(true);
    assertNotNull(find(a, "Review selection · 2 selected"));
    ((CheckBox) described(a, "Select one.txt")).setChecked(false);
    assertNotNull(find(a, "Review selection · 1 selected"));
  }

  @Test
  public void b07_aRebuiltScreenKeepsItsPlaceAndSelection() throws Exception {
    ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = c.get();
    pump(a);
    File keep = file("keep.txt", 3);
    select(a, Storage.fileItem(context, keep));
    set(a, "method", "gutmann");
    set(a, "verify", false);
    go(a, "erase");
    c.recreate();
    MainActivity b = c.get();
    pump(b);
    assertNotSame(a, b);
    assertEquals("erase", get(b, "route"));
    assertEquals("gutmann", get(b, "method"));
    assertEquals(false, get(b, "verify"));
    assertEquals(Collections.singleton(keep.getPath()), selection(b).keySet());
    assertTrue(screen(b).contains("keep.txt"));
  }

  @Test
  public void b07_theSelectionSurvivesAndroidEndingTheApp() throws Exception {
    ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = c.get();
    pump(a);
    File keep = file("keep.txt", 3), gone = file("gone.txt", 3);
    select(a, Storage.fileItem(context, keep));
    select(a, Storage.fileItem(context, gone));
    go(a, "erase");
    Bundle saved = new Bundle();
    c.pause().stop().saveInstanceState(saved);
    pump(a);
    c.destroy();
    set(MainActivity.class, "keptSelection", null); // A new process starts without these.
    AndroidTests.reset();
    gone.delete();
    MainActivity b = Robolectric.buildActivity(MainActivity.class).setup(saved).get();
    pump(b);
    assertEquals("erase", get(b, "route"));
    assertEquals(Collections.singleton(keep.getPath()), selection(b).keySet());
    // An ordinary new start does not bring an old selection back.
    MainActivity d = open();
    assertEquals(0, selection(d).size());
    assertNull(PrivateState.get(context).record("draft"));
  }

  @Test
  public void b07_aReportCanStillBeSavedAfterTheScreenIsRebuilt() throws Exception {
    JSONObject report = state.sign(new JSONObject().put("status", "Completed"));
    ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = c.get();
    pump(a);
    call(a, "export", new Class<?>[] {JSONObject.class, boolean.class}, report, false);
    Bundle saved = new Bundle();
    c.pause().stop().saveInstanceState(saved);
    pump(a);
    c.destroy();
    set(MainActivity.class, "keptExport", null);
    Uri target = Uri.parse("content://reports/one.json");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Shadows.shadowOf(context.getContentResolver()).registerOutputStream(target, out);
    MainActivity b = Robolectric.buildActivity(MainActivity.class).setup(saved).get();
    pump(b);
    save(b, target);
    assertEquals("Report exported", toast());
    assertTrue(PrivateState.valid(new JSONObject(out.toString("UTF-8"))));
    // With nothing left to save, the user is told.
    ByteArrayOutputStream none = new ByteArrayOutputStream();
    Shadows.shadowOf(context.getContentResolver()).registerOutputStream(target, none);
    save(b, target);
    assertEquals("Export failed", title());
  }

  void save(MainActivity a, Uri target) throws Exception {
    call(
        a,
        "onActivityResult",
        new Class<?>[] {int.class, int.class, Intent.class},
        103,
        Activity.RESULT_OK,
        new Intent().setData(target));
    pump(a);
  }

  @Test
  public void b08_theNotificationOpensTheProgressScreen() throws Exception {
    EraseService s = Robolectric.buildService(EraseService.class).create().get();
    Notification n = (Notification) call(s, "notification", new Class<?>[0]);
    Intent i = Shadows.shadowOf(n.contentIntent).getSavedIntent();
    int reuse = Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP;
    assertEquals(reuse, i.getFlags() & reuse);
    MainActivity a = open();
    EraseService.running = true;
    call(a, "onNewIntent", new Class<?>[] {Intent.class}, i);
    assertEquals("progress", get(a, "route"));
    // Other apps can start this screen too, so nothing else is accepted.
    go(a, "home");
    for (String other : new String[] {"settings", "erase", "reports"})
      call(a, "onNewIntent", new Class<?>[] {Intent.class}, new Intent().putExtra("open", other));
    assertEquals("home", get(a, "route"));
    EraseService.running = false;
    call(a, "onNewIntent", new Class<?>[] {Intent.class}, new Intent().putExtra("open", "progress"));
    assertEquals("home", get(a, "route"));
  }

  @Test
  public void b09_dialogsAreHiddenFromScreenCapture() throws Exception {
    MainActivity a = open();
    int secure = WindowManager.LayoutParams.FLAG_SECURE;
    call(a, "message", new Class<?>[] {String.class, String.class}, "One", "Two");
    assertEquals(secure, dialog().getWindow().getAttributes().flags & secure);
    call(a, "scanFiles", new Class<?>[] {File.class, boolean.class}, box, false);
    Dialog progress = ShadowDialog.getLatestDialog();
    assertTrue(progress instanceof ProgressDialog);
    assertEquals(secure, progress.getWindow().getAttributes().flags & secure);
    pump(a);
    state.put("screenPrivacy", false);
    call(a, "message", new Class<?>[] {String.class, String.class}, "One", "Two");
    assertEquals(0, dialog().getWindow().getAttributes().flags & secure);
  }

  @Test
  public void b10_reviewShowsWhatIsInsideAChosenFolder() throws Exception {
    file("Mixed/photo.jpg", 3);
    file("Mixed/taxes.pdf", 3);
    MainActivity a = open();
    browse(a, box, "images");
    ((CheckBox) described(a, "Select Mixed")).setChecked(true);
    call(a, "prepare");
    pump(a);
    View review = dialog().getWindow().getDecorView();
    String t = text(review);
    assertTrue(t, t.contains("You ticked “Mixed” while only photos were showing."));
    assertTrue(t, t.contains("1 folder will be deleted as well, once empty."));
    assertTrue(t, t.contains("hidden files"));
    find(review, "Show every file").performClick();
    ListView list = (ListView) Shadows.shadowOf(dialog()).getView();
    assertEquals(3, list.getAdapter().getCount());
    StringBuilder all = new StringBuilder();
    for (int n = 0; n < 3; n++)
      all.append(((TextView) list.getAdapter().getView(n, null, list)).getText()).append('\n');
    assertTrue(all.toString().contains("taxes.pdf"));
  }

  @Test
  public void b11_aPresetLoadsWhatIsStillThere() throws Exception {
    File one = file("Receipts/r1.pdf", 10).getParentFile(), two = file("Bills/b.pdf", 9);
    state.savePreset(
        "Weekly", "zero", true, new JSONArray().put(one.getPath()).put(two.getPath()));
    wipe(one);
    MainActivity a = open();
    call(a, "loadPreset", new Class<?>[] {JSONObject.class}, preset(0));
    pump(a);
    assertEquals(Collections.singleton(two.getPath()), selection(a).keySet());
    assertEquals("Some places were left out", title());
    assertTrue(message().startsWith("1 place "));
    // Once the folder is back, the same preset works again.
    file("Receipts/r2.pdf", 10);
    call(a, "loadPreset", new Class<?>[] {JSONObject.class}, preset(0));
    pump(a);
    assertEquals(2, selection(a).size());
    wipe(one);
    wipe(two);
    call(a, "loadPreset", new Class<?>[] {JSONObject.class}, preset(0));
    pump(a);
    assertEquals("Nothing to load", title());
    assertEquals("an empty preset leaves the selection alone", 2, selection(a).size());
  }

  JSONObject preset(int n) {
    return state.array("presets").optJSONObject(n);
  }

  @Test
  public void b12_cameraFilesIncludeVideosAndTheFilterIsShown() throws Exception {
    file("IMG_1.jpg", 3);
    file("VID_1.mp4", 3);
    file("notes.txt", 3);
    MainActivity a = open();
    browse(a, box, "camera");
    String t = screen(a);
    assertTrue(t.contains("IMG_1.jpg") && t.contains("VID_1.mp4") && !t.contains("notes.txt"));
    assertTrue(t.contains("Showing only photos and videos."));
    find(a, "Showing only photos and videos.").performClick();
    assertTrue(screen(a).contains("notes.txt"));
    assertFalse(screen(a).contains("Showing only"));
    AllFiles.allowed = false;
    Shadows.shadowOf((Application) context)
        .denyPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
    call(a, "mediaMenu");
    Shadows.shadowOf(dialog()).clickOnItem(1);
    Intent picker = Shadows.shadowOf(a).getNextStartedActivityForResult().intent;
    assertArrayEquals(
        new String[] {"image/*", "video/*"},
        picker.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
  }

  @Test
  public void b14_dataLeftByAStoppedFreeSpaceRunIsRemovedAndReported() throws Exception {
    state.put(
        "activeJob",
        new JSONObject()
            .put("started", System.currentTimeMillis() - 60000)
            .put("freeSpace", true)
            .put("scope", "Free-space best effort"));
    File left = new File(context.getExternalFilesDir(null), "ishred-temporary-x");
    assertTrue(left.mkdirs());
    Files.write(new File(left, "part-0").toPath(), new byte[3 * 1024 * 1024]);
    MainActivity a = open();
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4));
    assertFalse(left.exists());
    assertEquals("Previous session interrupted", title());
    assertTrue(message(), message().contains("free-space overwrite before it finished"));
    assertTrue(message(), message().contains("3.00 MiB"));
    assertFalse(message().contains("partly or fully overwritten"));
    // One report is kept, and only one, however often the app is opened.
    assertEquals(1, state.reports().length());
    assertEquals("Interrupted", state.reports().getJSONObject(0).getString("status"));
    JSONObject report = state.report(state.reports().getJSONObject(0).getString("id"));
    assertTrue(PrivateState.valid(report));
    open();
    assertEquals(1, state.reports().length());
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertTrue(state.object("activeJob").getBoolean("acknowledged"));
    assertNotNull(a);
  }

  @Test
  public void b15_deletingWithoutOverwritingClaimsNoWrittenBytes() throws Exception {
    JSONObject p = run(job("delete", file("a", 5000), file("b", 5000), file("c", 5000)));
    assertEquals(0, p.getLong("bytesWritten"));
    assertEquals(0, Disk.writes);
    assertEquals(15000, p.getLong("logicalBytesRemoved"));
    assertEquals(3, p.getInt("completed"));
    assertFalse(p.getBoolean("readBackRequested"));
    JSONObject o = run(job("zero", file("a", 5000)));
    assertEquals(5000, o.getLong("bytesWritten"));
  }

  @Test
  public void b16_historyIsKeptOutOfTheSettingsFile() throws Exception {
    File settings = new File(context.getNoBackupFilesDir(), "metadata.enc");
    long before = settings.length();
    JSONArray entries = new JSONArray();
    for (int n = 0; n < 3000; n++)
      entries.put(new JSONObject().put("item", n).put("status", "Overwrite completed"));
    JSONObject big = state.sign(new JSONObject().put("status", "Completed").put("entries", entries));
    for (int n = 0; n < 10; n++) state.report(big);
    assertEquals(10, state.reports().length());
    assertTrue("settings grew to " + settings.length(), settings.length() < before + 4096);
    AndroidTests.reset();
    assertEquals(10, PrivateState.get(context).reports().length());
  }

  @Test
  public void b16_reportsAndPresetsFromOlderVersionsAreMoved() throws Exception {
    JSONObject one = state.sign(new JSONObject().put("status", "Completed").put("completed", 1));
    JSONObject two = state.sign(new JSONObject().put("status", "Stopped").put("completed", 2));
    state.put("reports", new JSONArray().put(two).put(one));
    state.put(
        "presets",
        new JSONArray()
            .put(
                new JSONObject()
                    .put("name", "Old")
                    .put("method", "zero")
                    .put("verify", true)
                    .put("refs", new JSONArray().put("/a").put("/b"))));
    // If a new file cannot be written, nothing is lost.
    File records = new File(context.getNoBackupFilesDir(), "records");
    wipe(records);
    assertTrue(records.createNewFile());
    state.migrate();
    assertEquals(2, state.array("reports").length());
    assertEquals(2, state.presetRefs(preset(0)).length());
    assertTrue(records.delete());
    open();
    assertEquals(0, state.array("reports").length());
    assertEquals(2, state.reports().length());
    assertEquals("Stopped", state.reports().getJSONObject(0).getString("status"));
    JSONObject moved = state.report(state.reports().getJSONObject(1).getString("id"));
    assertTrue(PrivateState.valid(moved));
    assertEquals(1, Reports.payload(moved).getInt("completed"));
    assertFalse(preset(0).has("refs"));
    assertEquals("[\"/a\",\"/b\"]", state.presetRefs(preset(0)).toString().replace("\\/", "/"));
    int files = records.list().length;
    state.migrate();
    assertEquals("a second start moves nothing", files, records.list().length);
  }

  @Test
  public void b16_twoScreensStartingAtOnceMoveEachReportOnce() throws Exception {
    JSONArray old = new JSONArray();
    for (int n = 0; n < 20; n++)
      old.put(state.sign(new JSONObject().put("status", "Completed").put("completed", n)));
    state.put("reports", old);
    Thread[] starts = new Thread[4];
    for (int n = 0; n < starts.length; n++) (starts[n] = new Thread(state::migrate)).start();
    for (Thread t : starts) t.join();
    assertEquals(20, state.reports().length());
    assertEquals(20, new File(context.getNoBackupFilesDir(), "records").list().length);
  }

  @Test
  public void b17_aKeyboardOrSwitchCanStartTheErase() throws Exception {
    MainActivity a = open();
    AlertDialog review = review(a, job("zero", file("x", 3)));
    TextView hold = (TextView) find(review.getWindow().getDecorView(), "Hold to erase");
    assertTrue(hold.isFocusable());
    // Not until the box is ticked.
    assertTrue(hold.performLongClick());
    assertTrue(review.isShowing());
    assertEquals("Tick the acknowledgement first", toast());
    CheckBox tick = tick(review.getWindow().getDecorView());
    tick.setChecked(true);
    assertTrue(hold.performLongClick());
    assertFalse(review.isShowing());
    assertEquals("progress", get(a, "route"));
  }

  AlertDialog review(MainActivity a, EraseService.Job job) throws Exception {
    call(
        a,
        "confirm",
        new Class<?>[] {EraseService.Job.class, long.class, long.class},
        job,
        (long) job.items.size(),
        3L);
    return dialog();
  }

  static CheckBox tick(View v) {
    if (v instanceof CheckBox) return (CheckBox) v;
    if (v instanceof ViewGroup)
      for (int n = 0; n < ((ViewGroup) v).getChildCount(); n++) {
        CheckBox c = tick(((ViewGroup) v).getChildAt(n));
        if (c != null) return c;
      }
    return null;
  }

  @Test
  public void b18_protectionIgnoresCapitalsAsAndroidDoes() throws Exception {
    state.put("protected", new JSONArray().put(new File(root, "dcim").getPath()));
    assertTrue(Storage.protectedPath(context, new File(root, "DCIM/Camera/x.jpg")));
    assertTrue(Storage.protectedPath(context, new File(root, "android/DATA/com.x/y")));
    assertFalse(Storage.protectedPath(context, new File(root, "DCIM-old/x.jpg")));
    // The folder's own spelling is what gets saved.
    file("Family Photos/a.jpg", 3);
    assertEquals(
        new File(box, "Family Photos").getPath(),
        Storage.trueCase(new File(box, "family PHOTOS")).getPath());
  }

  @Test
  public void b18_aFolderCanBeProtectedFromTheBrowser() throws Exception {
    File f = file("Keep/a.txt", 3), other = file("other.txt", 3);
    MainActivity a = open();
    select(a, Storage.fileItem(context, f));
    select(a, Storage.fileItem(context, other));
    browse(a, f.getParentFile(), "all");
    find(a, "Protect").performClick();
    assertEquals(f.getParent(), state.array("protected").getString(0));
    assertEquals("protected", get(a, "route"));
    assertEquals(Collections.singleton(other.getPath()), selection(a).keySet());
    // Protecting a whole storage would block everything, so it asks first.
    browse(a, root, "all");
    find(a, "Protect").performClick();
    assertEquals("Protect everything on this storage?", title());
    assertEquals(1, state.array("protected").length());
  }

  @Test
  public void b19_filesOnAMemoryCardCanBeErased() throws Exception {
    Disk.card = box.getPath();
    File f = file("card.jpg", 200000);
    EraseService.Job job = job("complement", f);
    assertFalse(job.items.get(0).stable);
    JSONObject p = run(job);
    assertEquals(p.toString(), "Completed", p.getString("status"));
    assertFalse(f.exists());
    // A file that really changed is still refused.
    File g = file("changed.jpg", 300);
    job = job("zero", g);
    file("changed.jpg", 301);
    p = run(job);
    assertEquals(0, p.getInt("completed"));
    assertTrue(original(g));
  }

  // ------------------------------------------------------------------ Low

  @Test
  public void b06_selectAllLeavesProtectedFilesOut() throws Exception {
    file("a.txt", 3);
    file("b.txt", 3);
    File keep = file("keep.txt", 3);
    state.put("protected", new JSONArray().put(keep.getPath()));
    MainActivity a = open();
    browse(a, box, "all");
    find(a, "Select all 3 matching files").performClick();
    assertEquals(2, selection(a).size());
    assertFalse(selection(a).containsKey(keep.getPath()));
    assertEquals("1 protected file was left out", toast());
  }

  @Test
  public void b22_readingAboutTheResultsDoesNotCloseThem() throws Exception {
    file("one.bin", 9);
    file("two.bin", 9);
    MainActivity a = open();
    scan(a, box, true);
    AlertDialog results = dialog();
    results.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals("About these results", title());
    assertTrue(results.isShowing());
  }

  @Test
  public void b21_oneUnreadableOrChangingItemDoesNotEndTheScan() throws Exception {
    file("ok/one.bin", 10);
    file("ok/two.bin", 10);
    File bad =
        new File(box, "bad") {
          public File[] listFiles() {
            return null;
          }

          public boolean isDirectory() {
            return true;
          }
        };
    File top =
        new File(box.getPath()) {
          public File getCanonicalFile() {
            return this;
          }

          public File[] listFiles() {
            return new File[] {new File(box, "ok"), bad};
          }
        };
    MainActivity a = open();
    scan(a, top, true);
    assertTrue(title(), title().startsWith("Duplicate copies · 1"));
    dialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertTrue(message(), message().contains("1 file or folder could not be read"));
  }

  @Test
  public void b23_oneFileChosenTwiceIsErasedOnce() throws Exception {
    File f = file("same.txt", 7);
    Storage.Item a = Storage.fileItem(context, f), b = new Storage.Item();
    b.ref = "content://" + DOCS + "/document/primary%3A" + box.getName() + "%2Fsame.txt";
    b.name = "same.txt";
    b.size = 7;
    b.inode = a.inode;
    b.dev = a.dev;
    for (List<Storage.Item> order : Arrays.asList(Arrays.asList(a, b), Arrays.asList(b, a))) {
      List<Storage.Item> out = Storage.expand(context, order, () -> false);
      assertEquals(1, out.size());
      assertTrue("the path is kept, because it can always be written", out.get(0).localFile());
    }
  }

  @Test
  public void b24_theLockDelayDoesNotFollowThePhonesClock() throws Exception {
    state.setPassword("812946".toCharArray());
    for (int n = 0; n < 9; n++) state.wrongTry();
    long wait = state.retryWait();
    assertTrue("wait " + wait, wait > 140000 && wait <= 150000);
    // Only elapsed time shortens it, up to its end.
    ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(60));
    assertTrue(state.retryWait() > 80000 && state.retryWait() <= 90000);
    MainActivity a = open();
    EditText e = new EditText(a);
    e.setText("812946");
    call(a, "authenticate", new Class<?>[] {EditText.class}, e);
    pump(a);
    assertEquals(false, get(a, "unlocked"));
    assertTrue(toast().startsWith("Try again in"));
    // Old clock-based delays from 1.0.4 cannot lock anyone out.
    state.rightTry();
    state.put("retryAfter", System.currentTimeMillis() + 365L * 86400000L);
    assertEquals(0, state.retryWait());
    e.setText("812946");
    call(a, "authenticate", new Class<?>[] {EditText.class}, e);
    pump(a);
    assertEquals(true, get(a, "unlocked"));
  }

  @Test
  public void b24_aRestartBeginsTheDelayAgain() throws Exception {
    android.provider.Settings.Global.putInt(
        context.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 5);
    for (int n = 0; n < 5; n++) state.wrongTry();
    ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(20));
    assertTrue(state.retryWait() <= 10000);
    android.provider.Settings.Global.putInt(
        context.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, 6);
    // After a restart the timer counts from zero, so what counts is the time since the restart.
    long expected = Math.max(0, 30000 - SystemClock.elapsedRealtime());
    assertEquals(expected, state.retryWait());
  }

  @Test
  public void b25_theLockCannotBeTurnedOffWithoutThePin() throws Exception {
    state.setPassword("812946".toCharArray());
    MainActivity a = open();
    call(a, "unlockDone");
    for (int item = 0; item < 2; item++) {
      go(a, "settings");
      described(a, "App lock enabled, Change password, locking or disable").performClick();
      Shadows.shadowOf(dialog()).clickOnItem(item);
      pump(a);
      assertTrue(state.b("lock", false));
      answer(a, "000000");
      assertEquals("PIN or password did not match", toast());
      assertTrue(state.b("lock", false));
    }
    assertEquals(2, state.l("failures", 0));
    described(a, "App lock enabled, Change password, locking or disable").performClick();
    Shadows.shadowOf(dialog()).clickOnItem(1);
    answer(a, "812946");
    assertFalse(state.b("lock", true));
  }

  void answer(MainActivity a, String pin) throws Exception {
    EditText box = edit(dialog().getWindow().getDecorView());
    assertNotNull("asks for the current PIN", box);
    box.setText(pin);
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    pump(a);
  }

  static EditText edit(View v) {
    if (v instanceof EditText) return (EditText) v;
    if (v instanceof ViewGroup)
      for (int n = 0; n < ((ViewGroup) v).getChildCount(); n++) {
        EditText e = edit(((ViewGroup) v).getChildAt(n));
        if (e != null) return e;
      }
    return null;
  }

  @Test
  public void b26_messagesWaitForTheLock() throws Exception {
    state.setPassword("812946".toCharArray());
    MainActivity a = open();
    pick(a, Uri.parse("content://com.example.cloud/document/1"));
    assertNull(dialog());
    call(a, "unlockDone");
    pump(a);
    assertEquals("Some items could not be selected", title());
  }

  @Test
  @Config(qualifiers = "w320dp-h640dp-xhdpi")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void b27_largeTextFitsTheBottomBar() throws Exception {
    try {
      for (float scale : new float[] {1f, 1.3f, 2f}) {
        RuntimeEnvironment.setFontScale(scale);
        MainActivity a = open();
        lay(a);
        ViewGroup nav = (ViewGroup) get(a, "nav");
        float d = a.getResources().getDisplayMetrics().density;
        for (int n = 0; n < 4; n++) {
          ViewGroup cell = (ViewGroup) nav.getChildAt(n);
          TextView label = (TextView) cell.getChildAt(1);
          String at = label.getText() + " at x" + scale;
          assertTrue(at, cell.getHeight() >= 64 * d - 1);
          assertTrue(at + " cut off", label.getBottom() <= cell.getHeight());
          assertTrue(
              at + " too short",
              label.getHeight() >= label.getLayout().getHeight() + label.getPaddingTop());
          assertTrue(
              at + " too wide", label.getPaint().measureText(label.getText().toString())
                  <= cell.getWidth());
          assertTrue(at + " icon", cell.getChildAt(0).getTop() >= 0);
        }
      }
    } finally {
      RuntimeEnvironment.setFontScale(1f);
    }
  }

  static void lay(MainActivity a) {
    View v = a.findViewById(android.R.id.content);
    android.util.DisplayMetrics m = a.getResources().getDisplayMetrics();
    v.measure(
        View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY));
    v.layout(0, 0, m.widthPixels, m.heightPixels);
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void b28_smallControlsAreLargeEnoughAndNamed() throws Exception {
    MainActivity a = open();
    select(a, Storage.fileItem(context, file("n.txt", 3)));
    for (String layout : new String[] {"cards", "compact", "detailed"}) {
      state.put("layout", layout);
      go(a, "erase");
      lay(a);
      large(a, described(a, "Remove n.txt"));
      browse(a, box, "all");
      lay(a);
      for (String label : new String[] {"‹ Parent", "Protect", "Sort / filter"})
        large(a, find(a, label));
      large(a, described(a, "Select n.txt"));
    }
    Design.Ring ring = new Design.Ring(a, 0xFFFFFFFF);
    ring.set(0.42f);
    assertEquals("42 percent done", String.valueOf(ring.getContentDescription()));
  }

  static void large(MainActivity a, View v) {
    float d = a.getResources().getDisplayMetrics().density;
    String size = v.getWidth() / d + " x " + v.getHeight() / d;
    assertTrue(size, v.getWidth() >= 48 * d - 1 && v.getHeight() >= 48 * d - 1);
  }

  @Test
  public void b29_theOpeningRespectsTheAnimationsSetting() throws Exception {
    MainActivity.openingOff = false;
    try {
      for (boolean on : new boolean[] {false, true}) {
        state.put("motion", on);
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().get();
        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        boolean shown = false;
        for (int n = 0; n < decor.getChildCount(); n++)
          shown |= decor.getChildAt(n) instanceof OpeningView;
        assertEquals(on, shown);
      }
    } finally {
      MainActivity.openingOff = true;
    }
  }

  @Test
  @Config(sdk = 35)
  public void b30_remindersAskOnlyWhenSwitchedOn() throws Exception {
    state.put("reminders", true);
    MainActivity a = open();
    go(a, "settings");
    ((Switch) described(a, "Weekly review reminder")).setChecked(false);
    assertNull(Shadows.shadowOf(a).getLastRequestedPermission());
    ((Switch) described(a, "Weekly review reminder")).setChecked(true);
    ShadowActivity.PermissionsRequest asked = Shadows.shadowOf(a).getLastRequestedPermission();
    assertEquals(android.Manifest.permission.POST_NOTIFICATIONS, asked.requestedPermissions[0]);
    a.onRequestPermissionsResult(asked.requestCode, asked.requestedPermissions, new int[] {-1});
    assertFalse("a reminder that cannot show is not left on", state.b("reminders", true));
    assertEquals("Reminder not switched on", title());
    assertFalse(((Switch) described(a, "Weekly review reminder")).isChecked());
  }

  @Test
  public void b31_backReturnsToTheScreenBeforeAndNeverCircles() throws Exception {
    MainActivity a = open();
    go(a, "settings");
    go(a, "help");
    a.onBackPressed();
    assertEquals("settings", get(a, "route"));
    a.onBackPressed();
    assertEquals("home", get(a, "route"));
    go(a, "tools");
    go(a, "protected");
    browse(a, root, "all");
    go(a, "settings");
    go(a, "protected");
    List<Object> seen = new ArrayList<>();
    for (int n = 0; n < 8 && !get(a, "route").equals("home"); n++) {
      a.onBackPressed();
      seen.add(get(a, "route"));
    }
    assertEquals("home", get(a, "route"));
    assertEquals(seen.toString(), new HashSet<>(seen).size(), seen.size());
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void b31_changingASettingKeepsThePlaceOnTheScreen() throws Exception {
    MainActivity a = open();
    go(a, "settings");
    lay(a);
    ((ScrollView) get(a, "scroll")).scrollTo(0, 1500);
    call(a, "render");
    lay(a);
    assertEquals(1500, ((ScrollView) get(a, "scroll")).getScrollY());
    go(a, "help");
    lay(a);
    assertEquals(0, ((ScrollView) get(a, "scroll")).getScrollY());
    a.onBackPressed();
    lay(a);
    assertEquals(1500, ((ScrollView) get(a, "scroll")).getScrollY());
    // A different folder starts at its top.
    for (int n = 0; n < 60; n++) file("many/f" + n, 1);
    browse(a, new File(box, "many"), "all");
    lay(a);
    ((ScrollView) get(a, "scroll")).scrollTo(0, 900);
    browse(a, box, "all");
    lay(a);
    assertEquals(0, ((ScrollView) get(a, "scroll")).getScrollY());
  }

  @Test
  public void b32_theWelcomeScreenStaysUntilItIsAnswered() throws Exception {
    state.put("welcomed", false);
    MainActivity a = open();
    assertTrue(screen(a).contains("Explore IShred"));
    assertFalse(state.b("welcomed", false));
    a.onConfigurationChanged(a.getResources().getConfiguration());
    assertTrue(screen(a).contains("Explore IShred"));
    find(a, "Explore IShred").performClick();
    assertEquals("home", get(a, "route"));
    assertTrue(state.b("welcomed", false));
  }

  @Test
  public void b33_waitingAndMissingAreSaidPlainly() throws Exception {
    MainActivity a = open();
    select(a, Storage.fileItem(context, file("x", 3)));
    go(a, "erase");
    find(a, "Review selection").performClick();
    assertTrue(screen(a).contains("Preparing selection…"));
    pump(a);
    assertFalse(screen(a).contains("Preparing selection…"));
    EraseService.running = true;
    call(a, "prepare");
    assertEquals("Wait until the erase that is running has finished", toast());
    EraseService.running = false;
    browse(a, new File(root, "NoSuchFolder"), "all");
    assertTrue(message(), message().contains("There is no “NoSuchFolder” folder"));
  }

  @Test
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void b34_compactIsSmallerOnEveryScreen() throws Exception {
    MainActivity a = open();
    for (int n = 0; n < 5; n++) select(a, Storage.fileItem(context, file("f" + n, 3)));
    Map<String, Integer> cards = new HashMap<>();
    for (String layout : new String[] {"cards", "compact"}) {
      state.put("layout", layout);
      for (String route : new String[] {"erase", "tools", "settings", "browser"}) {
        if (route.equals("browser")) browse(a, box, "all");
        else go(a, route);
        lay(a);
        int height = ((ViewGroup) get(a, "body")).getHeight();
        if (layout.equals("cards")) cards.put(route, height);
        else assertTrue(route + " " + height + " / " + cards.get(route), height < cards.get(route));
      }
    }
  }

  @Test
  public void b35_shortcutsAndPresetsLeaveSettingsAlone() throws Exception {
    File thumbs = new File(root, "Pictures/.thumbnails");
    thumbs.mkdirs();
    try {
      MainActivity a = open();
      call(a, "mediaMenu");
      Shadows.shadowOf(dialog()).clickOnItem(6);
      Shadows.shadowOf(dialog()).clickOnItem(0);
      pump(a);
      assertEquals(thumbs, get(a, "browser"));
      assertFalse(state.b("hidden", false));
      state.savePreset("Fast", "zero", false, new JSONArray().put(file("z", 2).getPath()));
      call(a, "loadPreset", new Class<?>[] {JSONObject.class}, preset(0));
      pump(a);
      assertEquals(false, get(a, "verify"));
      assertTrue("the usual choice is unchanged", state.b("verify", true));
    } finally {
      wipe(thumbs);
    }
  }

  @Test
  public void b36_onlyTheRealAndroidFolderIsReserved() throws Exception {
    assertFalse(Storage.protectedPath(context, new File(root, "Backup/Android/database/x")));
    assertFalse(Storage.protectedPath(context, new File(root, "Backup/Android/data/x")));
    assertTrue(Storage.protectedPath(context, new File(root, "Android/data/com.x/file")));
    assertTrue(Storage.protectedPath(context, new File("/storage/1234-ABCD/Android/obb/x")));
    assertFalse(Storage.protectedPath(context, new File("/storage/1234-ABCD/DCIM/x.jpg")));
  }

  @Test
  public void b37_accessToPickedFilesIsGivenBack() throws Exception {
    MainActivity a = open();
    ContentResolver r = context.getContentResolver();
    int both = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    Uri done = DocumentsContract.buildDocumentUri(DOCS, "primary:done.txt");
    Uri chosen = DocumentsContract.buildDocumentUri(DOCS, "primary:chosen.txt");
    Uri tree = DocumentsContract.buildTreeDocumentUri(DOCS, "primary:Weekly");
    for (Uri u : new Uri[] {done, chosen, tree}) r.takePersistableUriPermission(u, both);
    Storage.Item i = new Storage.Item();
    i.ref = chosen.toString();
    select(a, i);
    String inTree =
        DocumentsContract.buildDocumentUriUsingTree(tree, "primary:Weekly").toString();
    state.savePreset("Weekly", "zero", true, new JSONArray().put(inTree));
    call(a, "tidyAccess");
    pump(a);
    assertEquals(new HashSet<>(Arrays.asList(chosen, tree)), held(r));
    // Nothing is taken away while an erase may still need it.
    selection(a).clear();
    EraseService.running = true;
    call(a, "tidyAccess");
    pump(a);
    assertEquals(2, held(r).size());
    EraseService.running = false;
    call(a, "tidyAccess");
    pump(a);
    assertEquals(Collections.singleton(tree), held(r));
  }

  static Set<Uri> held(ContentResolver r) {
    Set<Uri> all = new HashSet<>();
    for (UriPermission p : r.getPersistedUriPermissions()) all.add(p.getUri());
    return all;
  }

  @Test
  public void b38_unlockingDoesNotWaitForOtherWork() throws Exception {
    state.setPassword("812946".toCharArray());
    MainActivity a = open();
    CountDownLatch gate = new CountDownLatch(1);
    for (String busy : new String[] {"worker", "painter"})
      ((ExecutorService) get(a, busy))
          .execute(
              () -> {
                try {
                  gate.await();
                } catch (InterruptedException ignored) {
                }
              });
    try {
      EditText e = new EditText(a);
      e.setText("812946");
      call(a, "authenticate", new Class<?>[] {EditText.class}, e);
      ((ExecutorService) get(a, "locksmith")).submit(() -> {}).get(30, TimeUnit.SECONDS);
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      assertEquals(true, get(a, "unlocked"));
    } finally {
      gate.countDown();
    }
  }

  @Test
  public void b38_oldPreviewsAreDroppedWhenTheListChanges() throws Exception {
    state.put("previews", true);
    for (int n = 0; n < 40; n++) file("p" + n + ".jpg", 10);
    MainActivity a = open();
    browse(a, box, "all");
    ThreadPoolExecutor painter = (ThreadPoolExecutor) get(a, "painter");
    CountDownLatch gate = new CountDownLatch(1);
    painter.getQueue().clear();
    painter.execute(
        () -> {
          try {
            gate.await();
          } catch (InterruptedException ignored) {
          }
        });
    for (int n = 0; n < 6; n++) call(a, "populateFiles");
    assertTrue("queued " + painter.getQueue().size(), painter.getQueue().size() <= 40);
    gate.countDown();
  }

  /** The settings file, able to run out of room after some writes. */
  void fillStorage(int allowed, String... only) throws Exception {
    android.util.AtomicFile real = (android.util.AtomicFile) get(state, "file");
    int[] count = {0};
    set(
        state,
        "file",
        new android.util.AtomicFile(real.getBaseFile()) {
          @Override
          public FileOutputStream startWrite() throws IOException {
            if (++count[0] > allowed) throw new IOException("No space left on device");
            return super.startWrite();
          }
        });
  }

  @Test
  public void b39_aReportThatCannotBeSavedIsNotAnInterruption() throws Exception {
    File records = new File(context.getNoBackupFilesDir(), "records");
    wipe(records);
    assertTrue(records.createNewFile()); // Reports cannot be saved, but settings can.
    try {
      JSONObject p = run(job("zero", file("q", 9)));
      assertEquals("Completed", p.getString("status"));
      assertFalse(state.object("activeJob").has("started"));
      assertTrue(EraseService.failure, EraseService.failure.contains("could not be saved"));
      open();
      Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4));
      assertNull("no false notice", dialog());
    } finally {
      records.delete();
    }
  }

  /** People, and the records that make them up, as Android's contacts store keeps them. */
  public static class People extends ContentProvider {
    /** record -> contact */
    static final Map<Long, Long> records = new TreeMap<>();

    static final Map<Long, String> names = new TreeMap<>();

    public boolean onCreate() {
      return true;
    }

    public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
      MatrixCursor c = new MatrixCursor(p);
      if (u.getPath().startsWith("/raw_contacts")) {
        long wanted = Long.parseLong(a[0]);
        boolean byContact = s.startsWith(ContactsContract.RawContacts.CONTACT_ID);
        for (Map.Entry<Long, Long> r : records.entrySet())
          if (byContact ? r.getValue() == wanted : r.getKey() == wanted)
            c.addRow(new Object[] {byContact ? r.getKey() : r.getValue()});
      } else
        for (Map.Entry<Long, String> n : names.entrySet())
          c.addRow(new Object[] {n.getKey(), n.getValue()});
      return c;
    }

    public String getType(Uri u) {
      return null;
    }

    public Uri insert(Uri u, ContentValues v) {
      return null;
    }

    public int delete(Uri u, String s, String[] a) {
      long contact = ContentUris.parseId(u);
      records.values().removeIf(c -> c == contact);
      return names.remove(contact) == null ? 0 : 1;
    }

    public int update(Uri u, ContentValues v, String s, String[] a) {
      return 0;
    }
  }

  @Test
  public void b42_aContactJoinedWithAnotherIsLeftAlone() throws Exception {
    Shadows.shadowOf((Application) context)
        .grantPermissions(
            android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.WRITE_CONTACTS);
    provide(new People(), "com.android.contacts");
    People.records.clear();
    People.names.clear();
    String[] who = {"Alice", "Bob", "Carol"};
    for (long n = 1; n <= 3; n++) {
      People.records.put(100 + n, n);
      People.names.put(n, who[(int) n - 1]);
    }
    MainActivity a = open();
    call(a, "contacts");
    pump(a);
    ListView list = dialog().getListView();
    for (int n : new int[] {0, 2}) list.performItemClick(null, n, n);
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    // While the user reads the warning, a sync joins Bob to Alice.
    People.records.put(102L, 1L);
    People.names.remove(2L);
    edit(dialog().getWindow().getDecorView()).setText("DELETE CONTACTS");
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    pump(a);
    assertEquals(new HashSet<>(Arrays.asList(101L, 102L)), People.records.keySet());
    assertTrue(message(), message().startsWith("1 contact removed. 0 could not"));
    assertTrue(message(), message().contains("1 had changed since you chose them"));
  }

  @Test
  public void b43_filesCanBeErasedWhenThePhoneIsFull() throws Exception {
    File f = file("big.bin", 200000);
    EraseService.Job job = job("zero", f);
    fillStorage(0);
    JSONObject p = run(job);
    assertEquals(1, p.getInt("completed"));
    assertFalse(f.exists());
    assertTrue(p.has("journalNote"));
    assertTrue(Reports.summary(EraseService.lastReport).contains("too full"));
  }

  @Test
  public void b44_aPassingKeyStoreFaultCanBeRetried() throws Exception {
    state.put("protected", new JSONArray().put("/storage/emulated/0/Keep"));
    AndroidTests.reset();
    Security.removeProvider("AndroidKeyStore");
    try {
      state = PrivateState.get(context);
      assertTrue(state.unavailable);
      assertFalse(state.recovered);
      try {
        state.put("motion", true);
        fail("Settings that could not be read were written over");
      } catch (IllegalStateException expected) {
      }
      MainActivity a = open();
      assertTrue(screen(a).contains("Settings could not be opened"));
      assertEquals(0, run(job("zero", file("x", 3))).optInt("completed"));
    } catch (NullPointerException noReport) {
      // The report is signed with the same key store, so there may be none to read.
    } finally {
      Security.addProvider(new AndroidTests.MemoryProvider());
    }
    assertTrue("nothing is erased while protection is unknown", new File(box, "x").exists());
    MainActivity a = open();
    find(a, "Try again").performClick();
    state = PrivateState.get(context);
    assertFalse(state.blocked());
    assertEquals("/storage/emulated/0/Keep", state.array("protected").getString(0));
  }

  // ------------------------------------------------------------------ Additions

  @Test
  public void namesAreScrambledBeforeDeletion() throws Exception {
    File f = file("Divorce papers.pdf", 20);
    List<String> names = Collections.synchronizedList(new ArrayList<>());
    Disk.card = null;
    java.nio.file.WatchService watch = box.toPath().getFileSystem().newWatchService();
    box.toPath().register(watch, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
    EraseService.Job job = job("zero", f);
    JSONObject p = run(job);
    assertFalse(f.exists());
    assertEquals(0, box.list().length);
    assertEquals(1, p.getInt("namesScrambled"));
    java.nio.file.WatchKey key = watch.poll(5, TimeUnit.SECONDS);
    if (key != null)
      for (java.nio.file.WatchEvent<?> e : key.pollEvents()) names.add(e.context().toString());
    watch.close();
    assertEquals(names.toString(), 3, names.size());
    for (String n : names) assertTrue(n, n.matches("[a-z0-9]{18}"));
    assertTrue(Reports.summary(EraseService.lastReport).contains("scrambled"));
  }

  @Test
  public void aFileThatCannotBeRenamedIsStillDeleted() throws Exception {
    File locked = new File(box, "locked");
    assertTrue(locked.mkdir());
    File f = file("locked/a.txt", 5);
    String random = Storage.randomName("a.txt");
    assertEquals("short names are filled out", 8, random.length());
    assertEquals(200, Storage.randomName(new String(new char[255]).replace('\0', 'é')).length());
    assertNotEquals(random, Storage.randomName("a.txt"));
    assertTrue(Storage.delete(context, Storage.fileItem(context, f)));
    assertFalse(f.exists());
  }

  @Test
  public void aFinishedNoticeAppearsUnlessTheUserIsWatching() throws Exception {
    NotificationManager nm = context.getSystemService(NotificationManager.class);
    run(job("zero", file("a", 3), file("b", 3)));
    Notification n = Shadows.shadowOf(nm).getNotification(EraseService.RESULT_ID);
    assertEquals("IShred · Erase finished", Shadows.shadowOf(n).getContentTitle().toString());
    assertTrue(Shadows.shadowOf(n).getContentText().toString().startsWith("2 completed"));
    assertFalse("no file names", Shadows.shadowOf(n).getContentText().toString().contains("box"));
    assertEquals(Notification.VISIBILITY_SECRET, n.visibility);
    MainActivity a = open();
    go(a, "progress");
    assertNull("seen, so removed", Shadows.shadowOf(nm).getNotification(EraseService.RESULT_ID));
    run(job("zero", file("c", 3)));
    assertNull(Shadows.shadowOf(nm).getNotification(EraseService.RESULT_ID));
    go(a, "home");
    run(job("zero", file("d", 3)));
    assertNotNull(Shadows.shadowOf(nm).getNotification(EraseService.RESULT_ID));
  }

  @Test
  public void eachDuplicateShowsWhichCopyStays() throws Exception {
    file("a/photo.jpg", 900);
    file("b/photo copy.jpg", 900);
    file("c/photo copy 2.jpg", 900);
    Files.write(file("different.jpg", 900).toPath(), new byte[900]);
    MainActivity a = open();
    scan(a, box, true);
    assertEquals("Duplicate copies · 2", title());
    String stays = "\nStays: " + new File(box, "a/photo.jpg").getPath();
    assertTrue(row(0).startsWith(new File(box, "b/photo copy.jpg").getPath()));
    assertTrue(row(0).endsWith(stays) && row(1).endsWith(stays));
    dialog().getListView().performItemClick(null, 0, 0);
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(
        Collections.singleton(new File(box, "b/photo copy.jpg").getPath()), selection(a).keySet());
  }
}
