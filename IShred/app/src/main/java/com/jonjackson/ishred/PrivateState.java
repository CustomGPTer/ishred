// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.content.Context;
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

/** Small encrypted settings/report store. Never stores file content or recovery codes. */
public final class PrivateState {
  static final int HISTORY_BYTES = 8 * 1024 * 1024;
  private static PrivateState instance;

  public static synchronized PrivateState get(Context c) {
    if (instance == null) instance = new PrivateState(c.getApplicationContext());
    return instance;
  }

  private final AtomicFile file;
  private JSONObject state;
  public final boolean recovered;
  private final String alias = "ishred.metadata.v1";

  private PrivateState(Context c) {
    file = new AtomicFile(new File(c.getNoBackupFilesDir(), "metadata.enc"));
    boolean bad = false;
    try {
      byte[] data = file.readFully();
      if (data.length < 28) throw new IOException("Truncated metadata");
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Arrays.copyOfRange(data, 0, 12)));
      cipher.updateAAD("IShred metadata v1".getBytes("UTF-8"));
      state =
          new JSONObject(
              new String(cipher.doFinal(Arrays.copyOfRange(data, 12, data.length)), "UTF-8"));
    } catch (FileNotFoundException e) {
      state = new JSONObject();
    } catch (Exception e) {
      state = new JSONObject();
      bad = true;
    }
    recovered = bad;
  }

  private SecretKey key() throws Exception {
    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
    ks.load(null);
    if (ks.containsAlias(alias)) return (SecretKey) ks.getKey(alias, null);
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

  private void save(JSONObject next) {
    if (recovered) throw new IllegalStateException("Encrypted settings could not be authenticated");
    FileOutputStream output = null;
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key());
      cipher.updateAAD("IShred metadata v1".getBytes("UTF-8"));
      byte[] encrypted = cipher.doFinal(next.toString().getBytes("UTF-8"));
      output = file.startWrite();
      output.write(cipher.getIV());
      output.write(encrypted);
      file.finishWrite(output);
      output = null;
      // AtomicFile can log a failed rename instead of throwing. Confirm the persisted envelope.
      MessageDigest expected = MessageDigest.getInstance("SHA-256");
      expected.update(cipher.getIV());
      expected.update(encrypted);
      MessageDigest actual = MessageDigest.getInstance("SHA-256");
      try (InputStream input = file.openRead()) {
        byte[] buffer = new byte[8192];
        int n;
        while ((n = input.read(buffer)) != -1) actual.update(buffer, 0, n);
      }
      if (!MessageDigest.isEqual(expected.digest(), actual.digest()))
        throw new IOException("Encrypted settings write could not be verified");
    } catch (Exception e) {
      if (output != null) file.failWrite(output);
      throw new IllegalStateException("Could not save encrypted settings", e);
    }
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

  private synchronized void putAll(JSONObject updates) {
    try {
      JSONObject next = new JSONObject(state.toString());
      Iterator<String> keys = updates.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        Object value = updates.get(key);
        if (value instanceof JSONObject) value = new JSONObject(value.toString());
        else if (value instanceof JSONArray) value = new JSONArray(value.toString());
        next.put(key, value);
      }
      save(next);
      state = next;
    } catch (JSONException e) {
      throw new IllegalStateException(e);
    }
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

  public synchronized void report(JSONObject report) {
    JSONObject retained = report;
    try {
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
      long used = retained.toString().getBytes("UTF-8").length;
      JSONArray old = array("reports"), out = new JSONArray();
      out.put(retained);
      for (int i = 0; i < Math.min(99, old.length()); i++) {
        JSONObject entry = old.optJSONObject(i);
        if (entry == null) continue;
        long bytes = entry.toString().getBytes("UTF-8").length;
        if (used + bytes > HISTORY_BYTES) break;
        out.put(entry);
        used += bytes;
      }
      put("reports", out);
    } catch (Exception e) {
      throw new IllegalStateException("Could not save encrypted report history", e);
    }
  }

  public synchronized void clearReports() {
    put("reports", new JSONArray());
  }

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
      updates.put("retryAfter", 0);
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
