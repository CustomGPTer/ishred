// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import android.util.Base64;
import java.io.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

/**
 * Small encrypted settings store, with one more encrypted file for each report and preset. Never
 * stores file content or recovery codes.
 */
public final class PrivateState {
  static final int HISTORY_BYTES = 8 * 1024 * 1024;
  static final int HISTORY_COUNT = 100;
  static final long LONGEST_WAIT = 300000L;
  private static final String SETTINGS = "IShred metadata v1", RECORD = "IShred record v1 ";
  private static PrivateState instance;

  public static synchronized PrivateState get(Context c) {
    if (instance == null) instance = new PrivateState(c.getApplicationContext());
    return instance;
  }

  /** Opens the settings again after a passing fault. Damaged settings stay blocked. */
  public static synchronized void reopen() {
    if (instance != null && instance.unavailable) instance = null;
  }

  private final Context context;
  private final Object moving = new Object();
  private final AtomicFile file;
  private final File records;
  private JSONObject state;

  /** The settings file is damaged or was changed by something else. */
  public final boolean recovered;

  /** The settings could not be opened this time, which may be a passing key store fault. */
  public final boolean unavailable;

  private final String alias = "ishred.metadata.v1";

  private PrivateState(Context c) {
    context = c;
    file = new AtomicFile(new File(c.getNoBackupFilesDir(), "metadata.enc"));
    records = new File(c.getNoBackupFilesDir(), "records");
    boolean damaged = false, failed = false;
    JSONObject found = null;
    for (int attempt = 0; found == null && !damaged && !failed; attempt++) {
      try {
        found = new JSONObject(new String(open(file.readFully(), SETTINGS), "UTF-8"));
      } catch (FileNotFoundException e) {
        // Only a missing file means a first start. A file that is there but will not open does not.
        if (!file.getBaseFile().exists()) found = new JSONObject();
        else failed = attempt >= 2;
      } catch (AEADBadTagException | JSONException | EOFException e) {
        damaged = true;
      } catch (Exception e) {
        failed = attempt >= 2;
      }
      if (found == null && !damaged && !failed) SystemClock.sleep(150);
    }
    state = found == null ? new JSONObject() : found;
    recovered = damaged;
    unavailable = failed;
  }

  /** Nothing may be erased while the settings, and so the protected folders, are unknown. */
  public boolean blocked() {
    return recovered || unavailable;
  }

  private SecretKey existingKey() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    SecretKey key = ks.containsAlias(alias) ? (SecretKey) ks.getKey(alias, null) : null;
    if (key == null) throw new KeyStoreException("Settings key is not available");
    return key;
  }

  private SecretKey key() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    if (ks.containsAlias(alias)) return (SecretKey) ks.getKey(alias, null);
    // A new key would make existing settings unreadable, so only a first start may create one.
    if (file.getBaseFile().exists()) throw new KeyStoreException("Settings key is not available");
    KeyGenerator kg = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    kg.init(
        new KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build());
    return kg.generateKey();
  }

  private byte[] open(byte[] data, String context) throws Exception {
    if (data.length < 28) throw new EOFException("Truncated metadata");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        Cipher.DECRYPT_MODE,
        existingKey(),
        new GCMParameterSpec(128, Arrays.copyOfRange(data, 0, 12)));
    cipher.updateAAD(context.getBytes("UTF-8"));
    return cipher.doFinal(Arrays.copyOfRange(data, 12, data.length));
  }

  /** Encrypts, writes, then reads the file back to be sure that it was saved. */
  private void write(AtomicFile target, JSONObject value, String context) {
    if (blocked()) throw new IllegalStateException("Encrypted settings could not be authenticated");
    FileOutputStream output = null;
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key());
      cipher.updateAAD(context.getBytes("UTF-8"));
      byte[] encrypted = cipher.doFinal(value.toString().getBytes("UTF-8"));
      output = target.startWrite();
      output.write(cipher.getIV());
      output.write(encrypted);
      target.finishWrite(output);
      output = null;
      // AtomicFile can log a failed rename instead of throwing. Confirm the persisted envelope.
      MessageDigest expected = MessageDigest.getInstance("SHA-256");
      expected.update(cipher.getIV());
      expected.update(encrypted);
      MessageDigest actual = MessageDigest.getInstance("SHA-256");
      try (InputStream input = target.openRead()) {
        byte[] buffer = new byte[8192];
        int n;
        while ((n = input.read(buffer)) != -1) actual.update(buffer, 0, n);
      }
      if (!MessageDigest.isEqual(expected.digest(), actual.digest()))
        throw new IOException("Encrypted settings write could not be verified");
    } catch (Exception e) {
      if (output != null) target.failWrite(output);
      throw new IllegalStateException("Could not save encrypted settings", e);
    }
  }

  private void save(JSONObject next) {
    write(file, next, SETTINGS);
  }

  public synchronized String s(String k, String d) {
    return state.optString(k, d);
  }

  public synchronized boolean b(String k, boolean d) {
    return state.optBoolean(k, d);
  }

  public synchronized long l(String k, long d) {
    return state.optLong(k, d);
  }

  public synchronized void put(String k, Object v) {
    try {
      JSONObject updates = new JSONObject();
      updates.put(k, v);
      putAll(updates);
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Copies the settings with these changes. JSONObject.NULL removes a value. */
  private JSONObject with(JSONObject updates) {
    try {
      JSONObject next = new JSONObject(state.toString());
      Iterator<String> keys = updates.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        Object value = updates.get(key);
        if (value == JSONObject.NULL) {
          next.remove(key);
          continue;
        }
        if (value instanceof JSONObject) value = new JSONObject(value.toString());
        else if (value instanceof JSONArray) value = new JSONArray(value.toString());
        next.put(key, value);
      }
      return next;
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  private synchronized void putAll(JSONObject updates) {
    JSONObject next = with(updates);
    save(next);
    state = next;
  }

  public synchronized JSONArray array(String k) {
    try {
      return new JSONArray(state.optJSONArray(k) == null ? "[]" : state.optJSONArray(k).toString());
    } catch (Exception e) {
      return new JSONArray();
    }
  }

  public synchronized JSONObject object(String k) {
    try {
      return new JSONObject(
          state.optJSONObject(k) == null ? "{}" : state.optJSONObject(k).toString());
    } catch (Exception e) {
      return new JSONObject();
    }
  }

  // Records: one encrypted file each, so that a settings change never rewrites them.

  private static String newId() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  private AtomicFile recordFile(String name) {
    if (!name.matches("[a-z]+(-[0-9a-f]+)?")) throw new IllegalArgumentException("Bad record name");
    return new AtomicFile(new File(records, name + ".enc"));
  }

  /** Saves a record and returns its size on disk. Slow, so call it from a background thread. */
  public long saveRecord(String name, JSONObject value) {
    if (!records.isDirectory() && !records.mkdirs() && !records.isDirectory())
      throw new IllegalStateException("Could not save encrypted settings");
    AtomicFile target = recordFile(name);
    write(target, value, RECORD + name);
    return target.getBaseFile().length();
  }

  /** The saved record, or null if it is missing or damaged. */
  public JSONObject record(String name) {
    try {
      return new JSONObject(new String(open(recordFile(name).readFully(), RECORD + name), "UTF-8"));
    } catch (Exception e) {
      return null;
    }
  }

  public void deleteRecord(String name) {
    recordFile(name).delete();
  }

  // Reports

  /** Newest first: id, status, finished, completed and bytes for each saved report. */
  public JSONArray reports() {
    return array("reportIndex");
  }

  public JSONObject report(String id) {
    return record("report-" + id);
  }

  private static JSONObject indexEntry(String id, JSONObject report, long bytes)
      throws JSONException {
    JSONObject p = new JSONObject(report.optString("payload", "{}"));
    return new JSONObject()
        .put("id", id)
        .put("status", p.optString("status", "Operation"))
        .put("finished", p.optLong("finished"))
        .put("completed", p.optInt("completed"))
        .put("bytes", bytes);
  }

  public void report(JSONObject report) {
    try {
      JSONObject retained = report;
      if (report.toString().getBytes("UTF-8").length > HISTORY_BYTES) {
        JSONObject summary = new JSONObject(report.getString("payload"));
        summary.remove("entries");
        summary.put(
            "historyNote",
            "Per-item details exceeded the local history size limit. The complete latest report can"
                + " be exported from the session screen before starting another session or closing"
                + " IShred.");
        retained = sign(summary);
      }
      String id = newId();
      long bytes = saveRecord("report-" + id, retained);
      List<String> dropped = new ArrayList<>();
      try {
        synchronized (this) {
          JSONArray index = new JSONArray().put(indexEntry(id, retained, bytes));
          addWithinBudget(index, bytes, array("reportIndex"), dropped);
          put("reportIndex", index);
        }
      } catch (Exception e) {
        deleteRecord("report-" + id);
        throw e;
      }
      for (String old : dropped) deleteRecord("report-" + old);
    } catch (Exception e) {
      throw new IllegalStateException("Could not save encrypted report history", e);
    }
  }

  private static void addWithinBudget(
      JSONArray index, long used, JSONArray older, List<String> dropped) {
    boolean full = false;
    for (int i = 0; i < older.length(); i++) {
      JSONObject entry = older.optJSONObject(i);
      if (entry == null) continue;
      used += entry.optLong("bytes");
      full |= index.length() >= HISTORY_COUNT || used > HISTORY_BYTES;
      if (full) dropped.add(entry.optString("id"));
      else index.put(entry);
    }
  }

  public void clearReports() {
    JSONArray old;
    synchronized (this) {
      old = array("reportIndex");
      try {
        putAll(
            new JSONObject()
                .put("reportIndex", new JSONArray())
                .put("reports", JSONObject.NULL));
      } catch (JSONException e) {
        throw new IllegalStateException(e);
      }
    }
    for (int i = 0; i < old.length(); i++)
      deleteRecord("report-" + old.optJSONObject(i).optString("id"));
  }

  // Presets

  public void savePreset(String name, String method, boolean verify, JSONArray refs)
      throws Exception {
    String id = newId();
    saveRecord("preset-" + id, new JSONObject().put("refs", refs));
    try {
      synchronized (this) {
        JSONObject preset =
            new JSONObject()
                .put("name", name)
                .put("method", method)
                .put("verify", verify)
                .put("id", id)
                .put("count", refs.length());
        put("presets", array("presets").put(preset));
      }
    } catch (Exception e) {
      deleteRecord("preset-" + id);
      throw e;
    }
  }

  /** The places that a preset holds. Null if they cannot be read. */
  public JSONArray presetRefs(JSONObject preset) {
    JSONArray refs = preset.optJSONArray("refs"); // Saved by 1.0.4 or earlier.
    if (refs != null) return refs;
    JSONObject record = record("preset-" + preset.optString("id", "0"));
    return record == null ? null : record.optJSONArray("refs");
  }

  public void deletePreset(int index) {
    String id;
    synchronized (this) {
      JSONArray all = array("presets"), out = new JSONArray();
      if (index < 0 || index >= all.length()) return;
      id = all.optJSONObject(index).optString("id", "");
      for (int n = 0; n < all.length(); n++) if (n != index) out.put(all.optJSONObject(n));
      put("presets", out);
    }
    if (!id.isEmpty()) deleteRecord("preset-" + id);
  }

  /**
   * Moves reports and presets saved by 1.0.4 and earlier out of the settings file. The old copies
   * are only removed in the same save that records the new ones, so a failure loses nothing.
   */
  public void migrate() {
    if (blocked()) return;
    // Two screens can start this at once, and each report must be moved only once.
    synchronized (moving) {
      moveOldRecords();
    }
  }

  private void moveOldRecords() {
    List<String> written = new ArrayList<>();
    try {
      JSONArray oldReports = array("reports"), oldPresets = array("presets");
      List<JSONObject> moved = new ArrayList<>();
      for (int i = 0; i < oldReports.length(); i++) {
        JSONObject report = oldReports.optJSONObject(i);
        if (report == null) continue;
        String id = newId();
        written.add("report-" + id);
        moved.add(indexEntry(id, report, saveRecord("report-" + id, report)));
      }
      JSONArray presets = new JSONArray();
      boolean presetsMoved = false;
      for (int i = 0; i < oldPresets.length(); i++) {
        JSONObject preset = oldPresets.optJSONObject(i);
        if (preset == null) continue;
        JSONArray refs = preset.optJSONArray("refs");
        if (refs != null) {
          String id = newId();
          written.add("preset-" + id);
          saveRecord("preset-" + id, new JSONObject().put("refs", refs));
          preset.remove("refs");
          preset.put("id", id).put("count", refs.length());
          presetsMoved = true;
        }
        presets.put(preset);
      }
      if (oldReports.length() > 0 || presetsMoved)
        synchronized (this) {
          JSONObject updates = new JSONObject().put("reports", JSONObject.NULL);
          if (presetsMoved) {
            if (array("presets").length() != oldPresets.length())
              throw new IllegalStateException("Presets changed; try again at the next start");
            updates.put("presets", presets);
          }
          if (!moved.isEmpty()) {
            JSONArray index = array("reportIndex");
            for (JSONObject entry : moved) index.put(entry);
            updates.put("reportIndex", index);
          }
          putAll(updates);
        }
      written.clear();
      removeOrphans();
    } catch (Exception e) {
      for (String name : written) deleteRecord(name);
    }
  }

  /** Clears records left by a save that was cut short. */
  private void removeOrphans() {
    File[] files = records.listFiles();
    if (files == null) return;
    Set<String> wanted = new HashSet<>(Arrays.asList("draft", "export"));
    synchronized (this) {
      for (String[] kind : new String[][] {{"reportIndex", "report-"}, {"presets", "preset-"}}) {
        JSONArray all = array(kind[0]);
        for (int i = 0; i < all.length(); i++)
          wanted.add(kind[1] + all.optJSONObject(i).optString("id"));
      }
      long old = System.currentTimeMillis() - 60 * 60 * 1000L;
      for (File f : files) {
        int dot = f.getName().indexOf('.');
        String name = dot < 0 ? f.getName() : f.getName().substring(0, dot);
        // A report being saved right now is not in the index yet, so leave recent files alone.
        if (!wanted.contains(name) && f.lastModified() < old) f.delete();
      }
    }
  }

  // App lock

  public void setPassword(char[] password) throws Exception {
    byte[] salt = new byte[24];
    new SecureRandom().nextBytes(salt);
    byte[] hash = derive(password, salt);
    JSONObject cred = new JSONObject();
    cred.put("salt", Base64.encodeToString(salt, Base64.NO_WRAP));
    cred.put("hash", Base64.encodeToString(hash, Base64.NO_WRAP));
    try {
      JSONObject updates = new JSONObject();
      updates.put("credential", cred);
      updates.put("lock", true);
      updates.put("failures", 0);
      updates.put("retryFor", 0);
      updates.put("retryAfter", JSONObject.NULL);
      putAll(updates);
    } finally {
      Arrays.fill(hash, (byte) 0);
    }
  }

  private static byte[] derive(char[] pass, byte[] salt) throws Exception {
    PBEKeySpec spec = new PBEKeySpec(pass, salt, 600000, 256);
    try {
      return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    } finally {
      spec.clearPassword();
    }
  }

  public boolean checkPassword(char[] password) throws Exception {
    JSONObject cred = object("credential");
    if (!cred.has("salt")) return false;
    byte[] actual = derive(password, Base64.decode(cred.getString("salt"), Base64.DEFAULT));
    try {
      return MessageDigest.isEqual(actual, Base64.decode(cred.getString("hash"), Base64.DEFAULT))
          && cred.toString().equals(object("credential").toString());
    } finally {
      Arrays.fill(actual, (byte) 0);
    }
  }

  public synchronized void disableLock() {
    try {
      JSONObject updates = new JSONObject();
      updates.put("lock", false);
      updates.put("credential", new JSONObject());
      updates.put("biometric", false);
      putAll(updates);
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  private int boots() {
    return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
  }

  /**
   * Milliseconds until another PIN may be tried. This runs on the phone's timer, not its clock, so
   * changing the date neither skips the wait nor stretches it. A restart begins the wait again.
   */
  public synchronized long retryWait() {
    long wait = Math.min(LONGEST_WAIT, state.optLong("retryFor", 0));
    if (wait <= 0) return 0;
    long up = SystemClock.elapsedRealtime();
    long since = boots() == state.optInt("retryBoot", -1) ? up - state.optLong("retryAt", 0) : up;
    return since < 0 ? wait : Math.max(0, wait - since);
  }

  public synchronized void wrongTry() {
    try {
      long failures = state.optLong("failures", 0) + 1;
      JSONObject updates = new JSONObject().put("failures", failures);
      if (failures >= 5)
        updates
            .put("retryFor", Math.min(LONGEST_WAIT, 30000L * (failures - 4)))
            .put("retryAt", SystemClock.elapsedRealtime())
            .put("retryBoot", boots());
      keep(updates);
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  public synchronized void rightTry() {
    if (state.optLong("failures", 0) == 0 && state.optLong("retryFor", 0) == 0) return;
    try {
      keep(
          new JSONObject()
              .put("failures", 0)
              .put("retryFor", 0)
              .put("retryAfter", JSONObject.NULL));
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Counts tries in memory even when full storage stops them being saved. */
  private void keep(JSONObject updates) {
    try {
      putAll(updates);
    } catch (IllegalStateException e) {
      state = with(updates);
    }
  }

  public JSONObject sign(JSONObject payload) throws Exception {
    String keyAlias = "ishred.report.signing.v1";
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    if (!ks.containsAlias(keyAlias)) {
      KeyPairGenerator gen =
          KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
      gen.initialize(
          new KeyGenParameterSpec.Builder(
                  keyAlias, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
              .setDigests(KeyProperties.DIGEST_SHA256)
              .setAlgorithmParameterSpec(new java.security.spec.ECGenParameterSpec("secp256r1"))
              .build());
      gen.generateKeyPair();
    }
    String text = payload.toString();
    Signature sig = Signature.getInstance("SHA256withECDSA");
    sig.initSign((PrivateKey) ks.getKey(keyAlias, null));
    sig.update(text.getBytes("UTF-8"));
    JSONObject out = new JSONObject();
    out.put("payload", text);
    out.put("signature", Base64.encodeToString(sig.sign(), Base64.NO_WRAP));
    out.put(
        "publicKey",
        Base64.encodeToString(
            ks.getCertificate(keyAlias).getPublicKey().getEncoded(), Base64.NO_WRAP));
    out.put("signatureAlgorithm", "SHA256withECDSA");
    return out;
  }

  public static boolean valid(JSONObject report) {
    try {
      Signature sig = Signature.getInstance("SHA256withECDSA");
      PublicKey key =
          KeyFactory.getInstance("EC")
              .generatePublic(
                  new java.security.spec.X509EncodedKeySpec(
                      Base64.decode(report.getString("publicKey"), Base64.DEFAULT)));
      sig.initVerify(key);
      sig.update(report.getString("payload").getBytes("UTF-8"));
      return sig.verify(Base64.decode(report.getString("signature"), Base64.DEFAULT));
    } catch (Exception e) {
      return false;
    }
  }
}
