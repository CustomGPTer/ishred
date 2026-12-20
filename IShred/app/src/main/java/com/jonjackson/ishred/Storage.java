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

  public static boolean protectedPath(Context c, File f) throws Exception {
    if (!f.getAbsolutePath().equals(f.getCanonicalPath())) return true;
    String path = f.getCanonicalPath();
    String root = Environment.getExternalStorageDirectory().getCanonicalPath();
    if (path.equals("/")
        || path.equals(root)
        || path.equals("/storage")
        || path.equals("/storage/emulated")
        || path.contains("/Android/data")
        || path.contains("/Android/obb")) return true;
    for (String p : new String[] {"/data", "/system", "/proc", "/dev", "/sys", "/vendor"})
      if (path.equals(p) || path.startsWith(p + "/")) return true;
    JSONArray excluded = PrivateState.get(c).array("protected");
    for (int i = 0; i < excluded.length(); i++) {
      String e = excluded.optString(i);
      if (path.equals(e) || path.startsWith(e + "/")) return true;
    }
    return false;
  }

  public static Item fileItem(Context c, File f) throws Exception {
    if (!f.getAbsolutePath().equals(f.getCanonicalPath()))
      throw new IOException("Symbolic links are excluded");
    Item i = new Item();
    i.ref = f.getCanonicalPath();
    i.name = f.getName();
    StructStat st = Os.lstat(i.ref);
    if (!OsConstants.S_ISREG(st.st_mode) && !OsConstants.S_ISDIR(st.st_mode))
      throw new IOException("Links and special files cannot be selected");
    i.directory = OsConstants.S_ISDIR(st.st_mode);
    i.size = i.directory ? 0 : st.st_size;
    i.modified = st.st_mtime;
    i.inode = st.st_ino;
    i.dev = st.st_dev;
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
        File base =
            parts[0].equalsIgnoreCase("primary")
                ? Environment.getExternalStorageDirectory()
                : new File("/storage", parts[0]);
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
      if ("com.android.providers.media.documents".equals(uri.getAuthority())) {
        String[] id = DocumentsContract.getDocumentId(uri).split(":", 2);
        if (id.length == 2) {
          long number = Long.parseLong(id[1]);
          if (number < 0) return null;
          Uri collection =
              id[0].equals("image")
                  ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                  : id[0].equals("video")
                      ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                      : id[0].equals("audio") ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI : null;
          if (collection != null) lookup = ContentUris.withAppendedId(collection, number);
        }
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
    }
    checkDocumentProtection(c, uri);
    if (!i.directory)
      try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(uri, "r")) {
        if (p == null) throw new IOException("Cannot inspect local file identity");
        StructStat st = Os.fstat(p.getFileDescriptor());
        if (!OsConstants.S_ISREG(st.st_mode)) throw new IOException("Choose a seekable local file");
        i.dev = st.st_dev;
        i.inode = st.st_ino;
        if (i.size < 0) i.size = st.st_size;
      }
    return i;
  }

  public static List<Item> expand(Context c, List<Item> roots, Stop stop) throws Exception {
    List<Item> out = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    for (Item i : roots) expandOne(c, i, out, seen, stop, 0);
    HashSet<String> fileIds = new HashSet<>();
    List<Item> unique = new ArrayList<>();
    for (Item i : out) {
      if (i.localFile() && !i.directory) {
        String key = i.dev + ":" + i.inode;
        if (!fileIds.add(key))
          throw new IOException(
              "The selection contains multiple links to one file. Review it before erasing.");
      }
      unique.add(i);
    }
    return unique;
  }

  private static void expandOne(
      Context c, Item i, List<Item> out, Set<String> seen, Stop stop, int depth) throws Exception {
    if (stop.stopped()) throw new EraseCore.Cancelled();
    if (depth > 64) throw new IOException("Folder nesting exceeds safety limit");
    if (seen.contains(i.ref)) return;
    seen.add(i.ref);
    if (out.size() + seen.size() > MAX_FILES * 2)
      throw new IOException("Select fewer than " + MAX_FILES + " items per operation");
    if (i.localFile() && protectedPath(c, new File(i.ref)))
      throw new IOException("Selection includes a protected folder: " + i.name);
    if (!i.localFile()) checkDocumentProtection(c, Uri.parse(i.ref));
    if (i.directory) {
      if (i.localFile()) {
        File[] files = new File(i.ref).listFiles();
        if (files == null) throw new IOException("Cannot list " + i.name);
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) expandOne(c, fileItem(c, f), out, seen, stop, depth + 1);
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
            expandOne(c, uriItem(c, child), out, seen, stop, depth + 1);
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
    if (now.directory != expected.directory
        || now.size != expected.size
        || now.modified != expected.modified
        || (!expected.directory && (now.inode != expected.inode || now.dev != expected.dev)))
      throw new IOException("Item changed since selection; review it again");
  }

  public static void delete(Context c, Item i) throws Exception {
    if (i.localFile()) {
      if (protectedPath(c, new File(i.ref))) throw new IOException("Protected location");
      StructStat st = Os.lstat(i.ref);
      if (st.st_ino != i.inode || st.st_dev != i.dev)
        throw new IOException("Item identity changed; not deleted");
      if (!new File(i.ref).delete())
        throw new IOException(
            i.directory ? "Folder is not empty or cannot be removed" : "File could not be deleted");
      if (!i.directory)
        try {
          android.media.MediaScannerConnection.scanFile(c, new String[] {i.ref}, null, null);
        } catch (Exception ignored) {
        }
    } else {
      if (i.directory)
        throw new IOException(
            "Document folders are retained to prevent recursive deletion of unreviewed files");
      Uri uri = Uri.parse(i.ref);
      checkDocumentProtection(c, uri);
      if (!i.directory)
        try (ParcelFileDescriptor p = c.getContentResolver().openFileDescriptor(uri, "r")) {
          if (p == null) throw new IOException("Cannot confirm file identity");
          StructStat st = Os.fstat(p.getFileDescriptor());
          if (st.st_dev != i.dev || st.st_ino != i.inode)
            throw new IOException("File identity changed; not deleted");
        }
      if (!DocumentsContract.deleteDocument(c.getContentResolver(), uri))
        throw new IOException("Provider did not confirm deletion");
    }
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
        if (st.st_ino != item.inode || st.st_dev != item.dev)
          throw new IOException("File identity changed");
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

    public void close() throws Exception {
      if (!closed) {
        closed = true;
        if (pfd != null) pfd.close();
        else Os.close(fd);
      }
    }
  }
}
