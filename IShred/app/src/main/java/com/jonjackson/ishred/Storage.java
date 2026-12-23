// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.system.*;
import java.io.*;
import java.security.SecureRandom;
import java.util.*;
import org.json.*;

/** Enumerates metadata only. Selection never copies user content into IShred. */
public final class Storage {
  public static final int MAX_FILES = 25000;

  public static final class Item {
    public String ref, name;
    public long size, modified, inode, dev;
    public boolean directory;
    public String source;

    /** False on memory cards and USB drives, where a file's number can change by itself. */
    public boolean stable = true;

    /** Android lets this file be read and deleted, but not overwritten. */
    public boolean readOnly;

    /** The document provider allows this file to be renamed. */
    public boolean canRename;

    /** What the browser was showing when this folder was ticked, if it was not showing it all. */
    public String filter;

    public boolean localFile() {
      return ref.startsWith("/");
    }
  }

  public interface Stop {
    boolean stopped();
  }

  public static boolean broad(Context c) {
    return Build.VERSION.SDK_INT >= 30
        ? Environment.isExternalStorageManager()
        : c.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == 0;
  }

  public static String limitations() {
    return "All eraser apps operating with the same Android permissions and storage access face"
        + " these limits. Flash wear levelling, remapped blocks and inaccessible areas mean"
        + " file overwriting cannot guarantee removal of every physical copy. More passes do"
        + " not bypass this. Read-back checks verify accessible bytes only. Other apps’"
        + " private data and remote backups are outside this app’s access.";
  }

  /** The places that may not be erased, read once so that long lists can be checked quickly. */
  static final class Protection {
    private final String root;
    private final List<String> folders = new ArrayList<>();

    Protection(Context c) throws IOException {
      root = Environment.getExternalStorageDirectory().getCanonicalPath();
      JSONArray chosen = PrivateState.get(c).array("protected");
      for (int i = 0; i < chosen.length(); i++) folders.add(chosen.optString(i));
    }

    /** The path must already be canonical, as an Item's is. */
    boolean covers(String path) {
      for (String whole : new String[] {"/", root, "/storage", "/storage/emulated"})
        if (path.equalsIgnoreCase(whole)) return true;
      String volume = root;
      if (path.startsWith("/storage/") && !within(path, "/storage/emulated")) {
        int end = path.indexOf('/', "/storage/".length());
        if (end > 0) volume = path.substring(0, end);
      }
      if (within(path, volume + "/Android/data") || within(path, volume + "/Android/obb"))
        return true;
      for (String p : new String[] {"/data", "/system", "/proc", "/dev", "/sys", "/vendor"})
        if (path.equals(p) || path.startsWith(p + "/")) return true;
      for (String folder : folders) if (within(path, folder)) return true;
      return false;
    }
  }

  /** True for the folder itself and all inside it. Shared storage ignores letter case. */
  static boolean within(String path, String folder) {
    return path.equalsIgnoreCase(folder)
        || (path.length() > folder.length()
            && path.charAt(folder.length()) == '/'
            && path.regionMatches(true, 0, folder, 0, folder.length()));
  }

  public static boolean protectedPath(Context c, File f) throws Exception {
    String path = f.getCanonicalPath();
    return !f.getAbsolutePath().equals(path) || new Protection(c).covers(path);
  }

  /** The folder's own spelling, for a path typed with other capitals. */
  static File trueCase(File typed) {
    if (typed.getParentFile() == null
        || typed.getPath().matches("/storage(/emulated(/[0-9]+)?|/[^/]+)?")
        || typed.equals(Environment.getExternalStorageDirectory())) return typed;
    File parent = trueCase(typed.getParentFile());
    String[] names = parent.list();
    if (names != null) {
      for (String name : names) if (name.equals(typed.getName())) return new File(parent, name);
      for (String name : names)
        if (name.equalsIgnoreCase(typed.getName())) return new File(parent, name);
    }
    return new File(parent, typed.getName());
  }

  /**
   * Only internal storage gives a file the same number for good. FAT and exFAT, used on most cards
   * and USB drives, make a new one up whenever the system looks at the file afresh.
   */
  private static boolean stable(Context c, long device) {
    try {
      return device == Os.lstat(Environment.getExternalStorageDirectory().getCanonicalPath()).st_dev
          || device == Os.lstat(c.getFilesDir().getCanonicalPath()).st_dev;
    } catch (Exception e) {
      return false;
    }
  }

  public static Item fileItem(Context c, File f) throws Exception {
    String path = f.getCanonicalPath();
    if (!f.getAbsolutePath().equals(path))
      throw new IOException("Symbolic links are excluded: " + f.getName());
    Item i = new Item();
    i.ref = path;
    i.name = f.getName();
    StructStat st = Os.lstat(i.ref);
    if (!OsConstants.S_ISREG(st.st_mode) && !OsConstants.S_ISDIR(st.st_mode))
      throw new IOException("Links and special files cannot be selected: " + i.name);
    i.directory = OsConstants.S_ISDIR(st.st_mode);
    i.size = i.directory ? 0 : st.st_size;
    i.modified = st.st_mtime;
    i.inode = st.st_ino;
    i.dev = st.st_dev;
    i.stable = stable(c, i.dev);
    i.source = "Shared storage";
    return i;
  }

  public static boolean localProvider(Uri u) {
    String a = u.getAuthority();
    return "com.android.externalstorage.documents".equals(a)
        || "com.android.providers.downloads.documents".equals(a)
        || "com.android.providers.media.documents".equals(a)
        || "media".equals(a);
  }

  public static File resolvedDocumentPath(Uri uri) {
    try {
      String id = DocumentsContract.getDocumentId(uri);
      if ("com.android.externalstorage.documents".equals(uri.getAuthority())) {
        String[] parts = id.split(":", 2);
        if (parts.length != 2) return null;
        File primary = Environment.getExternalStorageDirectory();
        File base;
        if (parts[0].equalsIgnoreCase("primary")) base = primary;
        // Android 10 names everything in Documents this way, however it was reached.
        else if (parts[0].equals("home")) base = new File(primary, Environment.DIRECTORY_DOCUMENTS);
        else if (parts[0].matches("[0-9A-Fa-f-]{4,}")) base = new File("/storage", parts[0]);
        else return null;
        File raw = new File(base, parts[1]);
        File f = raw.getCanonicalFile();
        if (!raw.getAbsolutePath().equals(f.getAbsolutePath()))
          throw new SecurityException("Symbolic links and indirect document paths are excluded");
        String root = base.getCanonicalPath();
        if (!f.getPath().equals(root) && !f.getPath().startsWith(root + "/"))
          throw new SecurityException("Outside selected volume");
        return f;
      }
      if (id.startsWith("raw:")) {
        File raw = new File(id.substring(4));
        File resolved = raw.getCanonicalFile();
        if (!raw.getAbsolutePath().equals(resolved.getAbsolutePath()))
          throw new SecurityException("Symbolic links and indirect document paths are excluded");
        return resolved;
      }
    } catch (SecurityException e) {
      throw e;
    } catch (Exception ignored) {
    }
    return null;
  }

  public static File resolvedDocumentPath(Context c, Uri uri) {
    File path = resolvedDocumentPath(uri);
    if (path != null) return path;
    Uri lookup = uri;
    String raw = null;
    try {
      boolean media = "com.android.providers.media.documents".equals(uri.getAuthority());
      boolean downloads = "com.android.providers.downloads.documents".equals(uri.getAuthority());
      String[] id = DocumentsContract.getDocumentId(uri).split(":", 2);
      Uri collection = null;
      if (media && id[0].equals("image")) collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
      if (media && id[0].equals("video")) collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
      if (media && id[0].equals("audio")) collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
      if ((media && id[0].equals("document")) || (downloads && id[0].equals("msf")))
        collection = MediaStore.Files.getContentUri("external");
      if (collection != null && id.length == 2) {
        long number = Long.parseLong(id[1]);
        if (number < 0) return null;
        lookup = ContentUris.withAppendedId(collection, number);
      }
      try (Cursor cur =
          c.getContentResolver()
              .query(lookup, new String[] {MediaStore.MediaColumns.DATA}, null, null, null)) {
        if (cur != null && cur.moveToFirst() && !cur.isNull(0)) raw = cur.getString(0);
      }
    } catch (Exception ignored) {
      return null;
    }
    if (raw == null || !raw.startsWith("/")) return null;
    try {
      File file = new File(raw);
      if (!file.getAbsolutePath().equals(file.getCanonicalPath()))
        throw new SecurityException("Symbolic links and indirect paths are excluded");
      return file;
    } catch (IOException ignored) {
      return null;
    }
  }

  /** Some of Android's file lists hand out files that can be deleted but not overwritten. */
  public static boolean writable(Context c, Uri uri) {
    try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(uri, "rw")) {
      return p != null;
    } catch (Exception e) {
      return false;
    }
  }

  public static void checkDocumentProtection(Context c, Uri uri) throws Exception {
    File path = resolvedDocumentPath(c, uri);
    if (path != null && protectedPath(c, path)) throw new IOException("This location is protected");
    if (path == null && PrivateState.get(c).array("protected").length() > 0)
      throw new IOException(
          "Cannot check protected folders for this document. Use shared-storage browsing instead.");
  }

  public static Item uriItem(Context c, Uri uri) throws Exception {
    if (!localProvider(uri))
      throw new IOException(
          "Choose a local file. Online and third-party providers are not processed.");
    Item i = new Item();
    i.ref = uri.toString();
    i.source = "Selected local document";
    try (Cursor cur =
        c.getContentResolver()
            .query(
                uri,
                new String[] {
                  DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                  DocumentsContract.Document.COLUMN_SIZE,
                  DocumentsContract.Document.COLUMN_MIME_TYPE,
                  DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                  DocumentsContract.Document.COLUMN_FLAGS
                },
                null,
                null,
                null)) {
      if (cur == null || !cur.moveToFirst()) throw new IOException("Cannot read this file");
      i.name = cur.getString(0);
      i.size = cur.isNull(1) ? -1 : cur.getLong(1);
      i.directory = DocumentsContract.Document.MIME_TYPE_DIR.equals(cur.getString(2));
      i.modified = cur.isNull(3) ? 0 : cur.getLong(3);
      int flags = cur.getInt(4);
      if ((flags & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) == 0)
        throw new IOException("Provider does not allow deleting this item");
      i.canRename = (flags & DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0;
    }
    checkDocumentProtection(c, uri);
    if (!i.directory)
      try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(uri, "r")) {
        if (p == null) throw new IOException("Cannot inspect local file identity");
        StructStat st = Os.fstat(p.getFileDescriptor());
        if (!OsConstants.S_ISREG(st.st_mode)) throw new IOException("Choose a seekable local file");
        i.dev = st.st_dev;
        i.inode = st.st_ino;
        i.stable = stable(c, i.dev);
        if (i.size < 0) i.size = st.st_size;
      }
    return i;
  }

  public static List<Item> expand(Context c, List<Item> roots, Stop stop) throws Exception {
    List<Item> out = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    Protection protection = new Protection(c);
    for (Item i : roots) expandOne(c, i, out, seen, stop, protection, 0);
    // The same file can be chosen in the browser and in Android's picker. Keep it once.
    Map<String, Integer> paths = new HashMap<>(), numbers = new HashMap<>();
    List<Item> unique = new ArrayList<>();
    for (Item i : out) {
      if (i.directory) {
        unique.add(i);
        continue;
      }
      File found = i.localFile() ? new File(i.ref) : resolvedDocumentPath(c, Uri.parse(i.ref));
      String path = found == null ? null : found.getPath();
      String number = i.stable ? i.dev + ":" + i.inode : null;
      Integer at = path == null ? null : paths.get(path);
      if (at == null && number != null) {
        at = numbers.get(number);
        if (at != null && i.localFile() && unique.get(at).localFile())
          throw new IOException(
              "\""
                  + i.name
                  + "\" and \""
                  + unique.get(at).name
                  + "\" are links to one file. Remove one of them before erasing.");
      }
      if (at == null) {
        at = unique.size();
        unique.add(i);
      } else if (i.localFile() && !unique.get(at).localFile()) unique.set(at, i);
      if (path != null) paths.put(path, at);
      if (number != null) numbers.put(number, at);
    }
    return unique;
  }

  private static void expandOne(
      Context c,
      Item i,
      List<Item> out,
      Set<String> seen,
      Stop stop,
      Protection protection,
      int depth)
      throws Exception {
    if (stop.stopped()) throw new EraseCore.Cancelled();
    if (depth > 64) throw new IOException("Folder nesting exceeds safety limit");
    if (seen.contains(i.ref)) return;
    seen.add(i.ref);
    if (out.size() + seen.size() > MAX_FILES * 2)
      throw new IOException("Select fewer than " + MAX_FILES + " items per operation");
    if (i.localFile()
        && (protection.covers(i.ref) || (depth == 0 && protectedPath(c, new File(i.ref)))))
      throw new IOException("Selection includes a protected folder: " + i.name);
    if (!i.localFile()) checkDocumentProtection(c, Uri.parse(i.ref));
    if (i.directory) {
      if (i.localFile()) {
        File[] files = new File(i.ref).listFiles();
        if (files == null) throw new IOException("Cannot list " + i.name);
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files)
          expandOne(c, fileItem(c, f), out, seen, stop, protection, depth + 1);
      } else {
        Uri root = Uri.parse(i.ref);
        Uri children =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                root, DocumentsContract.getDocumentId(root));
        try (Cursor cur =
            c.getContentResolver()
                .query(
                    children,
                    new String[] {DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                    null,
                    null,
                    null)) {
          if (cur == null) throw new IOException("Cannot enumerate this folder");
          while (cur.moveToNext()) {
            Uri child = DocumentsContract.buildDocumentUriUsingTree(root, cur.getString(0));
            expandOne(c, uriItem(c, child), out, seen, stop, protection, depth + 1);
          }
        }
      }
    }
    out.add(i);
    if (out.size() > MAX_FILES) throw new IOException("Too many items selected");
  }

  public static void validate(Context c, Item expected) throws Exception {
    Item now =
        expected.localFile()
            ? fileItem(c, new File(expected.ref))
            : uriItem(c, Uri.parse(expected.ref));
    if (expected.localFile() && protectedPath(c, new File(expected.ref)))
      throw new IOException("Protected location");
    // Cards and USB drives round times to two seconds once a file leaves the system's memory.
    long slack = expected.stable ? 0 : expected.localFile() ? 2 : 2000;
    if (now.directory != expected.directory
        || now.size != expected.size
        || Math.abs(now.modified - expected.modified) > slack
        || (!expected.directory
            && expected.stable
            && (now.inode != expected.inode || now.dev != expected.dev)))
      throw new IOException("Item changed since selection; review it again");
  }

  private static boolean same(Item expected, StructStat now) {
    if (expected.stable || expected.directory)
      return !expected.stable || (now.st_ino == expected.inode && now.st_dev == expected.dev);
    return now.st_size == expected.size
        && (!expected.localFile() || Math.abs(now.st_mtime - expected.modified) <= 2);
  }

  /**
   * Deletes one item, after giving it a meaningless name so that the old one is harder to recover.
   * Returns true if the name was replaced first.
   */
  public static boolean delete(Context c, Item i) throws Exception {
    if (i.localFile()) {
      File file = new File(i.ref);
      if (protectedPath(c, file)) throw new IOException("Protected location");
      if (!same(i, Os.lstat(i.ref))) throw new IOException("Item identity changed; not deleted");
      if (i.directory) {
        String[] left = file.list();
        if (left == null || left.length > 0)
          throw new IOException("Folder is not empty or cannot be removed");
      }
      File last = scramble(file);
      if (!last.delete()) {
        if (last != file) last.renameTo(file);
        throw new IOException(
            i.directory ? "Folder is not empty or cannot be removed" : "File could not be deleted");
      }
      if (!i.directory)
        try {
          android.media.MediaScannerConnection.scanFile(
              c, new String[] {i.ref, last.getPath()}, null, null);
        } catch (Exception ignored) {
        }
      return last != file;
    }
    if (i.directory)
      throw new IOException(
          "Document folders are retained to prevent recursive deletion of unreviewed files");
    Uri uri = Uri.parse(i.ref), last = uri;
    checkDocumentProtection(c, uri);
    try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(uri, "r")) {
      if (p == null) throw new IOException("Cannot confirm file identity");
      if (!same(i, Os.fstat(p.getFileDescriptor())))
        throw new IOException("File identity changed; not deleted");
    }
    if (i.canRename)
      try {
        Uri renamed =
            DocumentsContract.renameDocument(c.getContentResolver(), uri, randomName(i.name));
        if (renamed != null) last = renamed;
      } catch (Exception ignored) {
        // The name is an extra. The file must still be deleted.
      }
    boolean deleted = false;
    try {
      deleted = DocumentsContract.deleteDocument(c.getContentResolver(), last);
    } finally {
      if (!deleted && last != uri)
        try {
          DocumentsContract.renameDocument(c.getContentResolver(), last, i.name);
        } catch (Exception ignored) {
        }
    }
    if (!deleted) throw new IOException("Provider did not confirm deletion");
    return last != uri;
  }

  /** Random letters and digits, as long as the old name so that it can fill the same space. */
  static String randomName(String old) {
    SecureRandom random = new SecureRandom();
    int length = 8;
    try {
      length = Math.max(8, Math.min(200, old.getBytes("UTF-8").length));
    } catch (Exception ignored) {
    }
    StringBuilder name = new StringBuilder(length);
    for (int n = 0; n < length; n++)
      name.append("abcdefghijklmnopqrstuvwxyz0123456789".charAt(random.nextInt(36)));
    return name.toString();
  }

  /** Renames up to three times. Returns where the item is now, or the same object if unchanged. */
  private static File scramble(File file) {
    File now = file;
    for (int n = 0; n < 3; n++) {
      File next = new File(file.getParentFile(), randomName(file.getName()));
      if (next.exists() || !now.renameTo(next)) break;
      now = next;
    }
    return now;
  }

  public static final class Access implements EraseCore.Access {
    private final java.io.FileDescriptor fd;
    private ParcelFileDescriptor pfd;
    private boolean closed;
    private final boolean writable;

    public Access(Context c, Item item) throws Exception {
      this(c, item, true);
    }

    public Access(Context c, Item item, boolean writable) throws Exception {
      this.writable = writable;
      validate(c, item);
      if (item.localFile())
        fd =
            Os.open(
                item.ref,
                (writable ? OsConstants.O_RDWR : OsConstants.O_RDONLY) | OsConstants.O_NOFOLLOW,
                0);
      else {
        pfd = c.getContentResolver().openFileDescriptor(Uri.parse(item.ref), writable ? "rw" : "r");
        if (pfd == null) throw new IOException("Cannot open file for overwrite");
        fd = pfd.getFileDescriptor();
      }
      try {
        StructStat st = Os.fstat(fd);
        if (!OsConstants.S_ISREG(st.st_mode)) throw new IOException("Not a seekable local file");
        if (item.stable && (st.st_ino != item.inode || st.st_dev != item.dev))
          throw new IOException("File identity changed");
        if (item.localFile()) {
          // While it is open, a file keeps its number on every kind of storage.
          StructStat path = Os.lstat(item.ref);
          if (st.st_ino != path.st_ino || st.st_dev != path.st_dev)
            throw new IOException("File identity changed");
        }
        if (writable && st.st_nlink > 1)
          throw new IOException("Files with multiple hard links are excluded");
        if (st.st_size != item.size) throw new IOException("File size changed");
        Os.lseek(fd, 0, OsConstants.SEEK_SET);
      } catch (Exception e) {
        close();
        throw e;
      }
    }

    public long size() throws Exception {
      return Os.fstat(fd).st_size;
    }

    public int read(byte[] b, int o, int n, long p) throws Exception {
      return Os.pread(fd, b, o, n, p);
    }

    public int write(byte[] b, int o, int n, long p) throws Exception {
      if (!writable) throw new IOException("This file was opened for review only");
      return Os.pwrite(fd, b, o, n, p);
    }

    public void sync() throws Exception {
      Os.fsync(fd);
    }

    /** Notes the file's own state after overwriting, so that the delete can recognise it. */
    void finished(Item item) throws Exception {
      if (item.localFile()) item.modified = Os.fstat(fd).st_mtime;
    }

    public void close() throws Exception {
      if (!closed) {
        closed = true;
        if (pfd != null) pfd.close();
        else Os.close(fd);
      }
    }
  }
}
