// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import static org.junit.Assert.*;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.security.keystore.KeyGenParameterSpec;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.security.*;
import java.security.cert.Certificate;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;

/** Android simulation. The in-memory test Keystore is not hardware validation. */
@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = {29, 35},
    qualifiers = "w360dp-h780dp-xxhdpi",
    manifest = Config.NONE,
    application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class AndroidTests {
  Context context;
  PrivateState state;

  @Before
  public void setup() throws Exception {
    MainActivity.openingOff = true;
    Security.removeProvider("BC");
    Security.insertProviderAt(new org.bouncycastle.jce.provider.BouncyCastleProvider(), 1);
    Security.removeProvider("AndroidKeyStore");
    Security.addProvider(new MemoryProvider());
    MemoryStore.keys.clear();
    MemoryStore.certs.clear();
    context = RuntimeEnvironment.getApplication();
    for (File f : context.getNoBackupFilesDir().listFiles())
      if (f.getName().startsWith("metadata.enc")) f.delete();
    File[] records = new File(context.getNoBackupFilesDir(), "records").listFiles();
    if (records != null) for (File f : records) f.delete();
    reset();
    state = PrivateState.get(context);
    state.put("welcomed", true);
    state.put("theme", "dark");
    state.put("motion", false);
  }

  static void reset() throws Exception {
    java.lang.reflect.Field f = PrivateState.class.getDeclaredField("instance");
    f.setAccessible(true);
    f.set(null, null);
  }

  @Test
  public void metadataEncryptedAndAuthenticated() throws Exception {
    state.put("sensitive", "CONFIDENTIAL_FILE_NAME");
    byte[] ciphertext =
        java.nio.file.Files.readAllBytes(
            new File(context.getNoBackupFilesDir(), "metadata.enc").toPath());
    assertFalse(new String(ciphertext, "ISO-8859-1").contains("CONFIDENTIAL_FILE_NAME"));
    reset();
    assertEquals("CONFIDENTIAL_FILE_NAME", PrivateState.get(context).s("sensitive", ""));
    ciphertext[ciphertext.length - 1] ^= 1;
    java.nio.file.Files.write(
        new File(context.getNoBackupFilesDir(), "metadata.enc").toPath(), ciphertext);
    reset();
    assertTrue(PrivateState.get(context).recovered);
  }

  @Test
  public void passwordAndPinVerification() throws Exception {
    state.setPassword("812946".toCharArray());
    assertTrue(state.checkPassword("812946".toCharArray()));
    assertFalse(state.checkPassword("812945".toCharArray()));
    assertTrue(state.b("lock", false));
    state.disableLock();
    assertFalse(state.b("lock", true));
  }

  @Test
  public void reportSigningRejectsTampering() throws Exception {
    JSONObject p = new JSONObject().put("status", "Completed").put("completed", 3);
    JSONObject signed = state.sign(p);
    assertTrue(PrivateState.valid(signed));
    signed.put("payload", "{\"status\":\"Changed\"}");
    assertFalse(PrivateState.valid(signed));
  }

  @Test
  public void historyRetainsAtMost100() throws Exception {
    for (int n = 0; n < 105; n++) state.report(new JSONObject().put("n", n));
    assertEquals(100, state.reports().length());
    assertEquals(104, state.report(state.reports().getJSONObject(0).getString("id")).getInt("n"));
    assertEquals(5, state.report(state.reports().getJSONObject(99).getString("id")).getInt("n"));
    File records = new File(context.getNoBackupFilesDir(), "records");
    assertEquals("dropped reports leave no file behind", 100, records.list().length);
    state.clearReports();
    assertEquals(0, state.reports().length());
    assertEquals(0, records.list().length);
  }

  @Test
  public void homeAndEveryMainScreenOpen() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
    go.setAccessible(true);
    for (String route :
        new String[] {
          "home",
          "erase",
          "tools",
          "reports",
          "settings",
          "help",
          "protected",
          "presets",
          "progress"
        }) {
      go.invoke(a, route);
      assertNotNull(a.findViewById(android.R.id.content));
    }
    controller.pause().stop().destroy();
  }

  @Test
  public void lockReturnsAfterBackgrounding() throws Exception {
    state.setPassword("912345".toCharArray());
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    assertTrue(allText(a.getWindow().getDecorView()).contains("Unlock IShred"));
    java.lang.reflect.Method done = MainActivity.class.getDeclaredMethod("unlockDone");
    done.setAccessible(true);
    done.invoke(a);
    assertTrue(allText(a.getWindow().getDecorView()).contains("Leave less behind"));
    controller.pause().stop().start().resume().visible();
    assertTrue(allText(a.getWindow().getDecorView()).contains("Unlock IShred"));
    controller.pause().stop().destroy();
  }

  @Test
  public void corruptMetadataBlocksErasureScreens() throws Exception {
    java.nio.file.Files.write(
        new File(context.getNoBackupFilesDir(), "metadata.enc").toPath(), new byte[] {1, 2, 3});
    reset();
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    assertTrue(
        allText(controller.get().getWindow().getDecorView())
            .contains("Encrypted settings unavailable"));
    controller.pause().stop().destroy();
  }

  @Test
  public void defaultReportsExcludeItemNames() throws Exception {
    assertFalse(state.b("detailedReports", false));
    assertTrue(state.b("history", true));
    assertEquals(0, state.array("presets").length());
    assertFalse(
        Storage.localProvider(
            android.net.Uri.parse("content://com.dropbox.documents/document/anything")));
    assertTrue(
        Storage.localProvider(
            android.net.Uri.parse(
                "content://com.android.externalstorage.documents/document/primary%3ADownload%2Ftest.txt")));
  }

  @Test
  public void documentPathsCannotEscapeVolume() throws Exception {
    File p =
        Storage.resolvedDocumentPath(
            android.net.Uri.parse(
                "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fdemo.txt"));
    assertEquals(
        new File(Environment.getExternalStorageDirectory(), "Download/demo.txt").getCanonicalPath(),
        p.getPath());
    try {
      Storage.resolvedDocumentPath(
          android.net.Uri.parse(
              "content://com.android.externalstorage.documents/document/primary%3A..%2F..%2Foutside"));
      fail("Traversal accepted");
    } catch (SecurityException expected) {
    }
  }

  @Test
  public void rootAndSystemLocationsProtected() throws Exception {
    assertTrue(Storage.protectedPath(context, new File("/")));
    assertTrue(Storage.protectedPath(context, new File("/data")));
    assertTrue(Storage.protectedPath(context, Environment.getExternalStorageDirectory()));
    File own = new File(Environment.getExternalStorageDirectory(), "Download/keep");
    state.put("protected", new JSONArray().put(own.getCanonicalPath()));
    assertTrue(Storage.protectedPath(context, new File(own, "child.txt")));
  }

  @Test
  @Config(sdk = 35, qualifiers = "w360dp-h780dp-xxhdpi")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void renderDesignPreviews() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
    go.setAccessible(true);
    File dir = new File("../build/design-review");
    dir.mkdirs();
    for (String route : new String[] {"home", "erase", "tools", "settings"}) {
      go.invoke(a, route);
      View view = a.findViewById(android.R.id.content);
      view.measure(
          View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
          View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY));
      view.layout(0, 0, 1080, 2340);
      Bitmap bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888);
      view.draw(new Canvas(bitmap));
      try (FileOutputStream out = new FileOutputStream(new File(dir, route + ".png"))) {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
      }
      bitmap.recycle();
    }
    controller.pause().stop().destroy();
  }

  @Test
  @Config(sdk = 35)
  public void systemAndKeyboardInsetsKeepNavigationClear() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Field f = MainActivity.class.getDeclaredField("root");
    f.setAccessible(true);
    View root = (View) f.get(a);
    WindowInsets bars =
        new WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, 90, 0, 72))
            .build();
    root.dispatchApplyWindowInsets(bars);
    assertEquals(90, root.getPaddingTop());
    assertEquals(72, root.getPaddingBottom());
    WindowInsets keyboard =
        new WindowInsets.Builder(bars)
            .setInsets(WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, 800))
            .build();
    root.dispatchApplyWindowInsets(keyboard);
    assertEquals(800, root.getPaddingBottom());
    controller.pause().stop().destroy();
  }

  @Test
  public void sensitiveDialogsCloseOnBackground() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method message =
        MainActivity.class.getDeclaredMethod("message", String.class, String.class);
    message.setAccessible(true);
    message.invoke(a, "Sensitive report", "Private metadata");
    AlertDialog dlg = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(dlg.isShowing());
    controller.pause().stop();
    assertFalse(dlg.isShowing());
    controller.destroy();
  }

  @Test
  public void providerFoldersCannotBeDeletedRecursively() throws Exception {
    Storage.Item folder = new Storage.Item();
    folder.directory = true;
    folder.ref =
        "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload";
    try {
      Storage.delete(context, folder);
      fail("Unsafe recursive document deletion accepted");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("retained"));
    }
  }

  @Test
  @Config(shadows = PosixShadow.class)
  public void androidFileAdapterOverwritesDisposableFile() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    File file = new File(folder, "sample.bin");
    try {
      java.nio.file.Files.write(file.toPath(), "DISPOSABLE DATA".getBytes("UTF-8"));
      Storage.Item item = Storage.fileItem(context, file);
      Storage.validate(context, item);
      try (Storage.Access access = new Storage.Access(context, item)) {
        EraseCore.Result r =
            EraseCore.overwrite(
                access, item.size, Patterns.get("zero"), true, () -> {}, (b, k, p, ps, t) -> {});
        assertTrue(r.verified);
      }
      for (byte b : java.nio.file.Files.readAllBytes(file.toPath())) assertEquals(0, b);
    } finally {
      file.delete();
      folder.delete();
    }
  }

  @Test
  public void changedSelectionRejectedBeforeOverwrite() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    File file = new File(folder, "sample.bin");
    try {
      java.nio.file.Files.write(file.toPath(), new byte[] {1, 2, 3});
      Storage.Item item = Storage.fileItem(context, file);
      java.nio.file.Files.write(file.toPath(), new byte[] {4, 5, 6, 7});
      try {
        Storage.validate(context, item);
        fail("Changed file accepted");
      } catch (IOException expected) {
      }
      assertArrayEquals(new byte[] {4, 5, 6, 7}, java.nio.file.Files.readAllBytes(file.toPath()));
    } finally {
      file.delete();
      folder.delete();
    }
  }

  @Test
  public void nonemptyFolderNotRemoved() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    Storage.Item item = Storage.fileItem(context, folder);
    File child = new File(folder, "unreviewed.txt");
    try {
      java.nio.file.Files.write(child.toPath(), new byte[] {9});
      try {
        Storage.delete(context, item);
        fail("Nonempty folder deleted");
      } catch (IOException expected) {
      }
      assertTrue(child.exists());
    } finally {
      child.delete();
      folder.delete();
    }
  }

  @Test
  @Config(shadows = PosixShadow.class)
  public void serviceWritesDeletesAndRecordsResult() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    File file = new File(folder, "sample.bin");
    org.robolectric.android.controller.ServiceController<EraseService> controller =
        Robolectric.buildService(EraseService.class).create();
    try {
      java.nio.file.Files.write(file.toPath(), new byte[] {1, 2, 3, 4, 5});
      EraseService.Job job = new EraseService.Job();
      job.method = "zero";
      job.verify = true;
      job.items.add(Storage.fileItem(context, file));
      EraseService.started = System.currentTimeMillis();
      EraseService.running = true;
      EraseService.cancel = false;
      EraseService.processed = 0;
      EraseService.completed = 0;
      EraseService.failed = 0;
      EraseService.failure = "";
      java.lang.reflect.Method execute =
          EraseService.class.getDeclaredMethod("execute", EraseService.Job.class);
      execute.setAccessible(true);
      execute.invoke(controller.get(), job);
      assertFalse(file.exists());
      assertEquals(1, EraseService.completed);
      assertEquals(0, EraseService.failed);
      JSONObject payload = Reports.payload(EraseService.lastReport);
      assertEquals("Completed", payload.getString("status"));
      assertEquals(5, payload.getLong("bytesWritten"));
      assertTrue(PrivateState.valid(EraseService.lastReport));
      assertFalse(payload.toString().contains("sample.bin"));
    } finally {
      controller.destroy();
      file.delete();
      folder.delete();
      EraseService.cancel = false;
      EraseService.running = false;
    }
  }

  /**
   * Test-only replacement for Robolectric's incomplete POSIX fstat/pread/pwrite stubs. Uses
   * disposable JVM files, not Android native syscalls.
   */
  @Implements(android.system.Os.class)
  public static class PosixShadow {
    static int lastFlags;
    static boolean corruptRead;
    static final Map<FileDescriptor, RandomAccessFile> handles = new IdentityHashMap<>();
    static final Map<FileDescriptor, File> paths = new IdentityHashMap<>();

    @Implementation
    public static FileDescriptor open(String path, int flags, int mode) throws Exception {
      lastFlags = flags;
      RandomAccessFile f = new RandomAccessFile(path, "rw");
      FileDescriptor fd = f.getFD();
      handles.put(fd, f);
      paths.put(fd, new File(path));
      return fd;
    }

    @Implementation
    public static android.system.StructStat lstat(String path) throws Exception {
      return stat(new File(path));
    }

    static android.system.StructStat stat(File f) throws Exception {
      long inode =
          java.nio.file.Files.readAttributes(
                  f.toPath(), java.nio.file.attribute.BasicFileAttributes.class)
              .fileKey()
              .hashCode();
      return new android.system.StructStat(
          1,
          inode,
          (f.isDirectory()
                  ? android.system.OsConstants.S_IFDIR
                  : android.system.OsConstants.S_IFREG)
              | 0600,
          1,
          0,
          0,
          0,
          f.length(),
          f.lastModified() / 1000,
          f.lastModified() / 1000,
          f.lastModified() / 1000,
          4096,
          1);
    }

    @Implementation
    public static android.system.StructStat fstat(FileDescriptor fd) throws Exception {
      return stat(paths.get(fd));
    }

    @Implementation
    public static int pread(FileDescriptor fd, byte[] b, int off, int count, long at)
        throws Exception {
      RandomAccessFile f = handles.get(fd);
      f.seek(at);
      int n = f.read(b, off, count);
      if (corruptRead && n > 0) b[off] ^= 1;
      return n;
    }

    @Implementation
    public static int pwrite(FileDescriptor fd, byte[] b, int off, int count, long at)
        throws Exception {
      RandomAccessFile f = handles.get(fd);
      f.seek(at);
      f.write(b, off, count);
      return count;
    }

    @Implementation
    public static long lseek(FileDescriptor fd, long at, int whence) throws Exception {
      handles.get(fd).seek(at);
      return at;
    }

    @Implementation
    public static void fsync(FileDescriptor fd) throws Exception {
      handles.get(fd).getFD().sync();
    }

    @Implementation
    public static void close(FileDescriptor fd) throws Exception {
      handles.remove(fd).close();
      paths.remove(fd);
    }
  }

  @Test
  public void firstOpeningHasScrollableContent() throws Exception {
    state.put("welcomed", false);
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    assertTrue(allText(a.getWindow().getDecorView()).contains("PRIVACY BY DESIGN"));
    ViewGroup content = a.findViewById(android.R.id.content);
    assertTrue(content.getChildAt(0) instanceof ScrollView);
    assertTrue(allText(content).contains("Explore IShred"));
    controller.pause().stop().destroy();
  }

  @Test
  public void documentSymlinksCannotSelectOutsideFolder() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    File target = new File(folder, "target.bin"), link = new File(folder, "link.bin");
    try {
      java.nio.file.Files.write(target.toPath(), new byte[] {1});
      java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath());
      android.net.Uri uri =
          android.provider.DocumentsContract.buildDocumentUri(
              "com.android.externalstorage.documents", "primary:" + folder.getName() + "/link.bin");
      try {
        Storage.resolvedDocumentPath(uri);
        fail("Document symlink accepted");
      } catch (SecurityException expected) {
      }
      assertArrayEquals(new byte[] {1}, java.nio.file.Files.readAllBytes(target.toPath()));
    } finally {
      link.delete();
      target.delete();
      folder.delete();
    }
  }

  private android.util.AtomicFile breakMetadataWrites() throws Exception {
    java.lang.reflect.Field f = PrivateState.class.getDeclaredField("file");
    f.setAccessible(true);
    android.util.AtomicFile original = (android.util.AtomicFile) f.get(state);
    File parent = new File(context.getNoBackupFilesDir(), "not-a-directory");
    java.nio.file.Files.write(parent.toPath(), new byte[] {1});
    f.set(state, new android.util.AtomicFile(new File(parent, "metadata.enc")));
    return original;
  }

  private void restoreMetadata(android.util.AtomicFile original) throws Exception {
    java.lang.reflect.Field f = PrivateState.class.getDeclaredField("file");
    f.setAccessible(true);
    f.set(state, original);
  }

  @Test
  public void failedSettingsSaveDoesNotChangeMemoryOrDisk() throws Exception {
    state.put("important", false);
    android.util.AtomicFile original = breakMetadataWrites();
    try {
      try {
        state.put("important", true);
        fail("Write failure ignored");
      } catch (IllegalStateException expected) {
      }
      assertFalse(state.b("important", true));
    } finally {
      restoreMetadata(original);
    }
    reset();
    assertFalse(PrivateState.get(context).b("important", true));
  }

  @Test
  public void lockEnableFailureDoesNotSaveHalfAConfiguration() throws Exception {
    android.util.AtomicFile original = breakMetadataWrites();
    try {
      try {
        state.setPassword("812946".toCharArray());
        fail("Write failure ignored");
      } catch (IllegalStateException expected) {
      }
      assertFalse(state.b("lock", false));
      assertEquals(0, state.object("credential").length());
    } finally {
      restoreMetadata(original);
    }
  }

  @Test
  public void lockDisableFailureRetainsTheExistingCredential() throws Exception {
    state.setPassword("812946".toCharArray());
    android.util.AtomicFile original = breakMetadataWrites();
    try {
      try {
        state.disableLock();
        fail("Write failure ignored");
      } catch (IllegalStateException expected) {
      }
      assertTrue(state.b("lock", false));
      assertTrue(state.checkPassword("812946".toCharArray()));
    } finally {
      restoreMetadata(original);
    }
    reset();
    assertTrue(PrivateState.get(context).b("lock", false));
  }

  @Test
  public void silentAtomicFileFailureIsDetected() throws Exception {
    state.put("important", false);
    java.lang.reflect.Field f = PrivateState.class.getDeclaredField("file");
    f.setAccessible(true);
    android.util.AtomicFile original = (android.util.AtomicFile) f.get(state);
    f.set(
        state,
        new android.util.AtomicFile(original.getBaseFile()) {
          @Override
          public void finishWrite(FileOutputStream out) {
            super.failWrite(out);
          }
        });
    try {
      try {
        state.put("important", true);
        fail("Discarded write accepted");
      } catch (IllegalStateException expected) {
      }
      assertFalse(state.b("important", true));
    } finally {
      restoreMetadata(original);
    }
    reset();
    assertFalse(PrivateState.get(context).b("important", true));
  }

  @Test
  public void storedObjectsDoNotAliasCallerOwnedJson() throws Exception {
    JSONObject input = new JSONObject().put("nested", new JSONObject().put("value", "original"));
    state.put("object", input);
    input.getJSONObject("nested").put("value", "changed");
    assertEquals("original", state.object("object").getJSONObject("nested").getString("value"));
    JSONArray list = new JSONArray().put(new JSONObject().put("value", 1));
    state.put("list", list);
    list.getJSONObject(0).put("value", 9);
    assertEquals(1, state.array("list").getJSONObject(0).getInt("value"));
  }

  @Test
  public void settingToggleRevertsWhenStorageWriteFails() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
    go.setAccessible(true);
    go.invoke(a, "settings");
    Switch toggle = (Switch) findDescription(a.getWindow().getDecorView(), "Animations");
    assertNotNull(toggle);
    assertFalse(toggle.isChecked());
    android.util.AtomicFile original = breakMetadataWrites();
    try {
      toggle.setChecked(true);
      assertFalse(toggle.isChecked());
      assertFalse(state.b("motion", true));
      assertTrue(
          allText(
                  org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                      .getWindow()
                      .getDecorView())
              .contains("Check that the phone has free storage"));
    } finally {
      restoreMetadata(original);
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void unresolvedDocumentCannotBypassProtectedFolders() throws Exception {
    android.net.Uri uri =
        android.provider.DocumentsContract.buildDocumentUri(
            "com.android.providers.downloads.documents", "msf:42");
    state.put(
        "protected",
        new JSONArray()
            .put(
                new File(Environment.getExternalStorageDirectory(), "Protected")
                    .getCanonicalPath()));
    try {
      Storage.checkDocumentProtection(context, uri);
      fail("Unresolved document bypassed protected folders");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("protected folders"));
    }
    state.put("protected", new JSONArray());
    Storage.checkDocumentProtection(context, uri);
  }

  public static class PathProvider extends ContentProvider {
    static String path;
    static boolean denied;

    @Override
    public boolean onCreate() {
      return true;
    }

    @Override
    public android.database.Cursor query(
        android.net.Uri uri, String[] projection, String selection, String[] args, String order) {
      if (denied) throw new SecurityException("Column access denied");
      android.database.MatrixCursor cursor =
          new android.database.MatrixCursor(
              new String[] {android.provider.MediaStore.MediaColumns.DATA});
      cursor.addRow(new Object[] {path});
      return cursor;
    }

    @Override
    public String getType(android.net.Uri uri) {
      return "image/jpeg";
    }

    @Override
    public android.net.Uri insert(android.net.Uri u, ContentValues v) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int delete(android.net.Uri u, String s, String[] args) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int update(android.net.Uri u, ContentValues v, String s, String[] args) {
      throw new UnsupportedOperationException();
    }
  }

  @Test
  public void mediaDocumentAliasHonoursProtectedFolder() throws Exception {
    File protectedDir = new File(Environment.getExternalStorageDirectory(), "Protected");
    PathProvider.path = new File(protectedDir, "private.jpg").getAbsolutePath();
    PathProvider.denied = false;
    PathProvider provider = new PathProvider();
    android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
    info.authority = "media";
    provider.attachInfo(context, info);
    org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media", provider);
    android.net.Uri uri =
        android.provider.DocumentsContract.buildDocumentUri(
            "com.android.providers.media.documents", "image:17");
    state.put("protected", new JSONArray().put(protectedDir.getCanonicalPath()));
    try {
      Storage.checkDocumentProtection(context, uri);
      fail("Media document alias bypassed protection");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("protected"));
    }
    PathProvider.denied = true;
    state.put("protected", new JSONArray());
    Storage.checkDocumentProtection(context, uri);
    PathProvider.denied = false;
  }

  @Test
  @Config(shadows = PosixShadow.class)
  public void duplicateReviewAdapterUsesReadOnlyAccess() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    File file = new File(folder, "review.bin");
    try {
      java.nio.file.Files.write(file.toPath(), new byte[] {1, 2, 3});
      Storage.Item item = Storage.fileItem(context, file);
      try (Storage.Access access = new Storage.Access(context, item, false)) {
        assertEquals(
            android.system.OsConstants.O_RDONLY,
            PosixShadow.lastFlags & android.system.OsConstants.O_ACCMODE);
        byte[] data = new byte[3];
        assertEquals(3, access.read(data, 0, 3, 0));
        assertArrayEquals(new byte[] {1, 2, 3}, data);
        try {
          access.write(data, 0, 3, 0);
          fail("Read-only adapter accepted a write");
        } catch (IOException expected) {
        }
      }
      assertArrayEquals(new byte[] {1, 2, 3}, java.nio.file.Files.readAllBytes(file.toPath()));
    } finally {
      file.delete();
      folder.delete();
    }
  }

  @Test
  public void completedTimerIsFrozenAndUsesUptime() throws Exception {
    EraseService.startedUptime = SystemClock.elapsedRealtime();
    EraseService.finishedUptime = -1;
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(4));
    assertEquals(4, EraseService.elapsedSeconds());
    EraseService.finishedUptime = SystemClock.elapsedRealtime();
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(50));
    assertEquals(4, EraseService.elapsedSeconds());
    EraseService.startedUptime = EraseService.finishedUptime = -1;
  }

  @Test
  public void queuedJobBlocksCleanupAndClearsPreviousResult() throws Exception {
    EraseService.running = false;
    EraseService.unstage();
    EraseService.lastReport = new JSONObject().put("old", true);
    try {
      assertTrue(EraseService.stage(new EraseService.Job()));
      assertTrue(EraseService.isBusy());
      assertNull(EraseService.lastReport);
      assertEquals(-1, EraseService.cleanup(context));
      assertFalse(EraseService.stage(new EraseService.Job()));
    } finally {
      EraseService.unstage();
    }
    assertFalse(EraseService.isBusy());
  }

  @Test
  public void interruptedSessionNoticeWaitsUntilUnlock() throws Exception {
    state.put("activeJob", new JSONObject().put("started", 1).put("completed", 7));
    state.setPassword("812946".toCharArray());
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    RepairTests.pump(a); // The start-up tidying runs in the background.
    org.robolectric.Shadows.shadowOf(Looper.getMainLooper())
        .idleFor(java.time.Duration.ofSeconds(1));
    AlertDialog before = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(before == null || !before.isShowing());
    java.lang.reflect.Method unlock = MainActivity.class.getDeclaredMethod("unlockDone");
    unlock.setAccessible(true);
    unlock.invoke(a);
    AlertDialog notice = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(notice.isShowing());
    assertTrue(allText(notice.getWindow().getDecorView()).contains("7 items had completed"));
    notice.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertTrue(state.object("activeJob").optBoolean("acknowledged"));
    controller.pause().stop().destroy();
  }

  @Test
  public void partialContactsGrantDoesNotRestartPermissionRequest() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    a.onRequestPermissionsResult(
        10,
        new String[] {
          android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.WRITE_CONTACTS
        },
        new int[] {0, -1});
    AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    assertTrue(
        allText(dialog.getWindow().getDecorView())
            .contains("Both read and write contacts permissions"));
    controller.pause().stop().destroy();
  }

  @Test
  @Config(sdk = 35, shadows = PdfApiShadow.class)
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void longPathsWrapAndPdfExportClosesItsApiDocument() throws Exception {
    char[] chars = new char[2000];
    Arrays.fill(chars, 'a');
    String token = "/storage/" + new String(chars);
    Paint paint = new Paint(3);
    paint.setTextSize(10);
    List<String> lines = Reports.wrap(token, paint, 490);
    assertTrue(lines.size() > 1);
    StringBuilder joined = new StringBuilder();
    for (String line : lines) {
      assertTrue(paint.measureText(line) <= 490.01f);
      joined.append(line);
    }
    assertEquals(token, joined.toString());
    JSONObject payload =
        new JSONObject()
            .put("status", "Completed")
            .put(
                "entries",
                new JSONArray()
                    .put(
                        new JSONObject()
                            .put("location", token)
                            .put("status", "Deleted without overwrite")));
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Reports.pdf(state.sign(payload), out);
    assertTrue(PdfApiShadow.closed);
    assertTrue(PdfApiShadow.pages > 0);
    assertEquals(PdfApiShadow.pages, PdfApiShadow.finishedPages);
    assertEquals("pdf-api-test", out.toString("UTF-8"));
  }

  @Test
  public void reportHistoryIsBoundedAndSummarisesOversizedDetails() throws Exception {
    char[] chars = new char[PrivateState.HISTORY_BYTES + 100];
    Arrays.fill(chars, 'x');
    JSONObject signed =
        state.sign(
            new JSONObject()
                .put("status", "Completed")
                .put("completed", 4)
                .put(
                    "entries",
                    new JSONArray().put(new JSONObject().put("name", new String(chars)))));
    state.report(signed);
    JSONObject retained = state.report(state.reports().getJSONObject(0).getString("id"));
    assertTrue(PrivateState.valid(retained));
    JSONObject payload = Reports.payload(retained);
    assertEquals(4, payload.getInt("completed"));
    assertFalse(payload.has("entries"));
    assertTrue(payload.has("historyNote"));
    assertTrue(
        state.reports().getJSONObject(0).getLong("bytes") < PrivateState.HISTORY_BYTES);
    assertTrue(Reports.payload(signed).has("entries"));
  }

  @Test
  @Config(shadows = PosixShadow.class)
  public void failedVerificationNeverDeletesAndReportsWrittenBytes() throws Exception {
    File folder =
        new File(
            Environment.getExternalStorageDirectory(), "IShred-disposable-" + UUID.randomUUID());
    assertTrue(folder.mkdirs());
    File file = new File(folder, "failure.bin");
    org.robolectric.android.controller.ServiceController<EraseService> controller =
        Robolectric.buildService(EraseService.class).create();
    try {
      java.nio.file.Files.write(file.toPath(), new byte[] {1, 2, 3, 4, 5});
      EraseService.Job job = new EraseService.Job();
      job.method = "zero";
      job.items.add(Storage.fileItem(context, file));
      EraseService.cancel = false;
      EraseService.running = true;
      EraseService.processed = 0;
      EraseService.completed = EraseService.failed = 0;
      EraseService.failure = "";
      PosixShadow.corruptRead = true;
      java.lang.reflect.Method execute =
          EraseService.class.getDeclaredMethod("execute", EraseService.Job.class);
      execute.setAccessible(true);
      execute.invoke(controller.get(), job);
      assertTrue(file.exists());
      assertArrayEquals(new byte[5], java.nio.file.Files.readAllBytes(file.toPath()));
      JSONObject payload = Reports.payload(EraseService.lastReport);
      assertEquals(5, payload.getLong("bytesWritten"));
      assertEquals(1, payload.getInt("failed"));
      assertEquals("Completed with issues", payload.getString("status"));
      assertTrue(PrivateState.valid(EraseService.lastReport));
    } finally {
      PosixShadow.corruptRead = false;
      controller.destroy();
      EraseService.running = false;
      EraseService.cancel = false;
      file.delete();
      folder.delete();
    }
  }

  @Test
  public void leavingCancelsPendingHoldToConfirm() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method confirm =
        MainActivity.class.getDeclaredMethod(
            "confirm", EraseService.Job.class, long.class, long.class);
    confirm.setAccessible(true);
    confirm.invoke(a, new EraseService.Job(), 1L, 1L);
    AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    CheckBox acknowledgement = findType(dialog.getWindow().getDecorView(), CheckBox.class);
    assertNotNull(acknowledgement);
    acknowledgement.setChecked(true);
    View hold = findText(dialog.getWindow().getDecorView(), "Hold to erase");
    assertNotNull(hold);
    MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1, 1, 0);
    hold.dispatchTouchEvent(down);
    down.recycle();
    controller.pause().stop();
    org.robolectric.Shadows.shadowOf(Looper.getMainLooper())
        .idleFor(java.time.Duration.ofSeconds(2));
    assertFalse(EraseService.isBusy());
    controller.destroy();
  }

  private static View findDescription(View v, String description) {
    if (description.contentEquals(
        v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++) {
        View found = findDescription(group.getChildAt(i), description);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static View findText(View v, String text) {
    if (v instanceof TextView && ((TextView) v).getText().toString().startsWith(text)) return v;
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++) {
        View found = findText(group.getChildAt(i), text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T extends View> T findType(View v, Class<T> type) {
    if (type.isInstance(v)) return type.cast(v);
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++) {
        T found = findType(group.getChildAt(i), type);
        if (found != null) return found;
      }
    }
    return null;
  }

  /**
   * Robolectric has no native PdfDocument backend. Test API orchestration only, not file
   * format/rendering.
   */
  @Implements(android.graphics.pdf.PdfDocument.class)
  public static class PdfApiShadow {
    static boolean closed;
    static int pages, finishedPages;

    @Implementation
    public void __constructor__() {
      closed = false;
      pages = finishedPages = 0;
    }

    @Implementation
    public android.graphics.pdf.PdfDocument.Page startPage(
        android.graphics.pdf.PdfDocument.PageInfo info) throws Exception {
      pages++;
      java.lang.reflect.Constructor<android.graphics.pdf.PdfDocument.Page> constructor =
          android.graphics.pdf.PdfDocument.Page.class.getDeclaredConstructor(
              Canvas.class, android.graphics.pdf.PdfDocument.PageInfo.class);
      constructor.setAccessible(true);
      return constructor.newInstance(
          new Canvas(
              Bitmap.createBitmap(
                  info.getPageWidth(), info.getPageHeight(), Bitmap.Config.ARGB_8888)),
          info);
    }

    @Implementation
    public void finishPage(android.graphics.pdf.PdfDocument.Page page) {
      finishedPages++;
    }

    @Implementation
    public void writeTo(OutputStream out) throws IOException {
      out.write("pdf-api-test".getBytes("UTF-8"));
    }

    @Implementation
    public void close() {
      closed = true;
    }
  }

  @Test
  public void completedScreenChangesControlsEvenWhenStatusWasAlreadyUpdated() throws Exception {
    EraseService.running = true;
    EraseService.stage = "Overwriting";
    EraseService.total = 1;
    EraseService.processed = 0;
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    try {
      java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
      go.setAccessible(true);
      go.invoke(a, "progress");
      assertNotNull(findText(a.getWindow().getDecorView(), "Stop erasure"));
      EraseService.stage = "Completed";
      java.lang.reflect.Method update = MainActivity.class.getDeclaredMethod("updateProgress");
      update.setAccessible(true);
      update.invoke(a);
      EraseService.lastReport = state.sign(new JSONObject().put("status", "Completed"));
      EraseService.running = false;
      org.robolectric.Shadows.shadowOf(Looper.getMainLooper())
          .idleFor(java.time.Duration.ofMillis(700));
      assertNotNull(findText(a.getWindow().getDecorView(), "View operation report"));
      assertNull(findText(a.getWindow().getDecorView(), "Stop erasure"));
      java.lang.reflect.Field field = MainActivity.class.getDeclaredField("ring");
      field.setAccessible(true);
      assertEquals(1f, ((Design.Ring) field.get(a)).fraction, 0.0001f);
    } finally {
      EraseService.running = false;
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void secondPointerCancelsHoldToConfirm() throws Exception {
    EraseService.running = false;
    EraseService.unstage();
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method confirm =
        MainActivity.class.getDeclaredMethod(
            "confirm", EraseService.Job.class, long.class, long.class);
    confirm.setAccessible(true);
    confirm.invoke(a, new EraseService.Job(), 1L, 1L);
    AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    findType(dialog.getWindow().getDecorView(), CheckBox.class).setChecked(true);
    View hold = findText(dialog.getWindow().getDecorView(), "Hold to erase");
    MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1, 1, 0);
    hold.dispatchTouchEvent(down);
    down.recycle();
    MotionEvent second = MotionEvent.obtain(0, 10, MotionEvent.ACTION_POINTER_DOWN, 1, 1, 0);
    hold.dispatchTouchEvent(second);
    second.recycle();
    org.robolectric.Shadows.shadowOf(Looper.getMainLooper())
        .idleFor(java.time.Duration.ofSeconds(2));
    assertFalse(EraseService.isBusy());
    controller.pause().stop().destroy();
  }

  // ---- 1.0.2 ----

  @Test
  public void weeklyReminderKeepsItsRhythmWhenTheAppIsReopened() {
    long week = ReminderReceiver.WEEK, anchor = 1_700_000_000_000L;
    // Reopened two days after switching on: still due on day 7, not day 9.
    assertEquals(anchor + week, ReminderReceiver.nextAfter(anchor, anchor + 2 * 86_400_000L));
    // Reopened on day 10: next is day 14.
    assertEquals(anchor + 2 * week, ReminderReceiver.nextAfter(anchor, anchor + 10 * 86_400_000L));
    // Exactly on a reminder time: the following week.
    assertEquals(anchor + 2 * week, ReminderReceiver.nextAfter(anchor, anchor + week));
    // No anchor yet, or a clock that went backwards: a week from now.
    assertEquals(5_000L + week, ReminderReceiver.nextAfter(0, 5_000L));
    assertEquals(5_000L + week, ReminderReceiver.nextAfter(5_000L + 3 * week, 5_000L));
  }

  @Test
  public void switchingRemindersOnStartsTheRhythmFromNow() {
    long before = System.currentTimeMillis();
    ReminderReceiver.enable(context, true);
    long anchor = state.l("reminderAnchor", 0);
    assertTrue(anchor >= before && anchor <= System.currentTimeMillis());
    // Scheduling again (as each app start does) keeps the same anchor.
    ReminderReceiver.schedule(context, true);
    assertEquals(anchor, state.l("reminderAnchor", 0));
    ReminderReceiver.enable(context, false);
  }

  @Test
  public void settingsShowReadableNamesAndTheAboutSection() throws Exception {
    state.put("theme", "amoled");
    state.put("layout", "compact");
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
    go.setAccessible(true);
    go.invoke(a, "settings");
    String text = allText(a.getWindow().getDecorView());
    assertTrue(text.contains("AMOLED black"));
    assertTrue(text.contains("Compact list"));
    assertFalse(text.contains("\namoled\n"));
    assertTrue(text.contains("Check for a newer version"));
    assertTrue(text.contains("More apps"));
    assertTrue(text.contains("Version " + Reports.appVersion(context)));
    controller.pause().stop().destroy();
  }

  @Test
  public void settingsLinksGoToTorusApps() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
    go.setAccessible(true);
    go.invoke(a, "settings");
    String text = allText(a.getWindow().getDecorView());
    assertTrue(text.contains("More apps"));
    assertTrue(text.contains("torusapps.com/ishred"));
    assertTrue(text.contains("torusapps.com/privacy"));
    assertTrue(text.contains("hello@torusapps.com"));
    assertEquals("https://torusapps.com/ishred/", MainActivity.SITE);
    controller.pause().stop().destroy();
  }

  @Test
  public void reportFooterNamesTheVersionThatMadeIt() throws Exception {
    JSONObject signed = state.sign(new JSONObject().put("status", "Completed").put("appVersion", "1.0.2"));
    assertTrue(Reports.summary(signed).contains("IShred 1.0.2"));
    JSONObject old = state.sign(new JSONObject().put("status", "Completed"));
    assertTrue(Reports.summary(old).contains("© Jonathan Jackson · IShred\n") || Reports.summary(old).endsWith("IShred"));
    assertFalse(Reports.appVersion(context).isEmpty());
  }

  @Test
  @Config(sdk = 35, qualifiers = "w393dp-h852dp-xxhdpi")
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void renderSiteScreens() throws Exception {
    File dir = new File("../build/site-shots");
    dir.mkdirs();
    state.put("welcomed", false);
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    shoot(a, dir, "opening", 0);
    java.lang.reflect.Method go = MainActivity.class.getDeclaredMethod("go", String.class);
    go.setAccessible(true);
    java.lang.reflect.Field unlocked = MainActivity.class.getDeclaredField("unlocked");
    unlocked.setAccessible(true);
    unlocked.set(a, true);
    go.invoke(a, "home");
    shoot(a, dir, "home", 0);
    @SuppressWarnings("unchecked")
    Map<String, Storage.Item> selected = (Map<String, Storage.Item>) field(a, "selected");
    String[][] files = {
      {"Payslips 2025.pdf", "/storage/emulated/0/Documents/Payslips 2025.pdf", "1843200"},
      {"IMG_20261102_181544.jpg", "/storage/emulated/0/DCIM/Camera/IMG_20261102_181544.jpg", "4718592"},
      {"Old passport scan.png", "/storage/emulated/0/Download/Old passport scan.png", "2621440"},
    };
    for (String[] f : files) {
      Storage.Item i = new Storage.Item();
      i.name = f[0];
      i.ref = f[1];
      i.size = Long.parseLong(f[2]);
      i.modified = 1795000000L;
      i.source = "Shared storage";
      selected.put(i.ref, i);
    }
    go.invoke(a, "erase");
    shoot(a, dir, "erase", 0);
    // The file browser part-way through a choice
    @SuppressWarnings("unchecked")
    List<Storage.Item> listing = (List<Storage.Item>) field(a, "listing");
    String[][] shown = {
      {"House move", "0"},
      {"Old contracts", "0"},
      {"Bank statement March.pdf", "412160"},
      {"Job offer 2024.pdf", "238592"},
      {"Payslips 2025.pdf", "1843200"},
      {"Tenancy agreement.pdf", "964608"},
    };
    for (String[] f : shown) {
      Storage.Item i = new Storage.Item();
      i.name = f[0];
      i.ref = "/storage/emulated/0/Documents/" + f[0];
      i.size = Long.parseLong(f[1]);
      i.directory = i.size == 0;
      listing.add(i);
    }
    java.lang.reflect.Field folder = MainActivity.class.getDeclaredField("browser");
    folder.setAccessible(true);
    folder.set(a, new File("/storage/emulated/0/Documents"));
    go.invoke(a, "browser");
    shoot(a, dir, "browse", 0);
    selected.clear();
    go.invoke(a, "tools");
    shoot(a, dir, "tools", 0);
    // A session part-way through
    EraseService.running = true;
    EraseService.stage = "Overwriting";
    EraseService.total = 3L * 9183232;
    EraseService.processed = 2L * 9183232 + 4_100_000;
    EraseService.written = EraseService.processed;
    EraseService.completed = 2;
    EraseService.failed = 0;
    EraseService.pass = 3;
    EraseService.passes = 3;
    EraseService.startedUptime = android.os.SystemClock.elapsedRealtime();
    EraseService.finishedUptime = -1;
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(83));
    go.invoke(a, "progress");
    shoot(a, dir, "progress", 0);
    EraseService.running = false;
    EraseService.stage = "Ready";
    EraseService.processed = EraseService.total = EraseService.written = 0;
    EraseService.completed = EraseService.pass = EraseService.passes = 0;
    EraseService.startedUptime = -1;
    for (int n = 0; n < 3; n++) {
      JSONObject p = new JSONObject();
      p.put("status", n == 1 ? "Completed with issues" : "Completed");
      p.put("finished", 1795500000000L - n * 2 * 86_400_000L);
      p.put("completed", new int[] {3, 11, 1}[n]);
      p.put("appVersion", "1.0.2");
      state.report(state.sign(p));
    }
    go.invoke(a, "reports");
    shoot(a, dir, "reports", 0);
    go.invoke(a, "protected");
    shoot(a, dir, "protected", 0);
    go.invoke(a, "settings");
    shoot(a, dir, "settings", 0);
    shoot(a, dir, "settings-about", 99999);
    state.put("theme", "light");
    go.invoke(a, "home");
    shoot(a, dir, "home-light", 0);
    state.put("theme", "dark");
    state.setPassword("482913".toCharArray());
    unlocked.set(a, false);
    go.invoke(a, "home");
    shoot(a, dir, "lock", 0);
    controller.pause().stop().destroy();
  }

  private static void collect(View v, List<ImageView> out) {
    if (v instanceof ImageView) out.add((ImageView) v);
    if (v instanceof ViewGroup)
      for (int n = 0; n < ((ViewGroup) v).getChildCount(); n++)
        collect(((ViewGroup) v).getChildAt(n), out);
  }

  private static Object field(Object o, String name) throws Exception {
    java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(o);
  }

  private static void shoot(MainActivity a, File dir, String name, int scrollY) throws Exception {
    int w = 1179, h = 2556;
    View view = a.findViewById(android.R.id.content);
    view.measure(
        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
    view.layout(0, 0, w, h);
    if (scrollY != 0) {
      ScrollView s = (ScrollView) field(a, "scroll");
      s.scrollTo(0, scrollY);
      view.layout(0, 0, w, h);
    }
    org.robolectric.shadows.ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS);
    Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    view.draw(new Canvas(bitmap));
    try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
      bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    bitmap.recycle();
  }

  private static String allText(View v) {
    StringBuilder s = new StringBuilder();
    if (v instanceof TextView) s.append(((TextView) v).getText()).append('\n');
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int n = 0; n < g.getChildCount(); n++) s.append(allText(g.getChildAt(n)));
    }
    return s.toString();
  }

  public static class MemoryProvider extends Provider {
    public MemoryProvider() {
      super("AndroidKeyStore", 1.0, "Test-only memory Keystore");
      put("KeyStore.AndroidKeyStore", MemoryStore.class.getName());
      put("KeyGenerator.AES", MemoryAES.class.getName());
      put("KeyPairGenerator.EC", MemoryEC.class.getName());
    }
  }

  public static class MemoryAES extends KeyGeneratorSpi {
    String alias;

    protected void engineInit(SecureRandom r) {}

    protected void engineInit(int n, SecureRandom r) {}

    protected void engineInit(AlgorithmParameterSpec p, SecureRandom r) {
      alias = ((KeyGenParameterSpec) p).getKeystoreAlias();
    }

    protected SecretKey engineGenerateKey() {
      byte[] b = new byte[32];
      new SecureRandom().nextBytes(b);
      SecretKey k = new SecretKeySpec(b, "AES");
      MemoryStore.keys.put(alias, k);
      return k;
    }
  }

  public static class MemoryEC extends KeyPairGeneratorSpi {
    String alias;

    public void initialize(int n, SecureRandom r) {}

    public void initialize(AlgorithmParameterSpec p, SecureRandom r) {
      alias = ((KeyGenParameterSpec) p).getKeystoreAlias();
    }

    public KeyPair generateKeyPair() {
      try {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC", "BC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair k = g.generateKeyPair();
        MemoryStore.keys.put(alias, k.getPrivate());
        MemoryStore.certs.put(alias, new TestCert(k.getPublic()));
        return k;
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    }
  }

  public static class TestCert extends Certificate {
    final PublicKey key;

    TestCert(PublicKey k) {
      super("X.509");
      key = k;
    }

    public byte[] getEncoded() {
      return key.getEncoded();
    }

    public void verify(PublicKey k) {}

    public void verify(PublicKey k, String p) {}

    public String toString() {
      return "Test certificate";
    }

    public PublicKey getPublicKey() {
      return key;
    }
  }

  public static class MemoryStore extends KeyStoreSpi {
    static Map<String, Key> keys = new HashMap<>();
    static Map<String, Certificate> certs = new HashMap<>();

    public Key engineGetKey(String a, char[] p) {
      return keys.get(a);
    }

    public Certificate[] engineGetCertificateChain(String a) {
      return new Certificate[] {certs.get(a)};
    }

    public Certificate engineGetCertificate(String a) {
      return certs.get(a);
    }

    public Date engineGetCreationDate(String a) {
      return new Date();
    }

    public void engineSetKeyEntry(String a, Key k, char[] p, Certificate[] c) {
      keys.put(a, k);
    }

    public void engineSetKeyEntry(String a, byte[] k, Certificate[] c) {}

    public void engineSetCertificateEntry(String a, Certificate c) {
      certs.put(a, c);
    }

    public void engineDeleteEntry(String a) {
      keys.remove(a);
    }

    public Enumeration<String> engineAliases() {
      return Collections.enumeration(keys.keySet());
    }

    public boolean engineContainsAlias(String a) {
      return keys.containsKey(a);
    }

    public int engineSize() {
      return keys.size();
    }

    public boolean engineIsKeyEntry(String a) {
      return keys.containsKey(a);
    }

    public boolean engineIsCertificateEntry(String a) {
      return certs.containsKey(a);
    }

    public String engineGetCertificateAlias(Certificate c) {
      return null;
    }

    public void engineStore(OutputStream s, char[] p) {}

    public void engineLoad(InputStream s, char[] p) {}
  }
}
