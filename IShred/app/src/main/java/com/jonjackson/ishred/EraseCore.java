// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import java.io.*;
import java.security.SecureRandom;
import java.util.Arrays;

/** Pure Java engine. The caller supplies an already authorised, identity-checked local target. */
public final class EraseCore {
  public interface Access extends AutoCloseable {
    long size() throws Exception;

    int read(byte[] b, int off, int len, long position) throws Exception;

    int write(byte[] b, int off, int len, long position) throws Exception;

    void sync() throws Exception;

    void close() throws Exception;
  }

  public interface Guard {
    void check() throws Exception;
  }

  public interface Progress {
    void update(long bytes, int pass, int passes, String stage);
  }

  public static final class Cancelled extends IOException {
    public Cancelled() {
      super("Stopped by you");
    }
  }

  public static final class Result {
    public long bytes;
    public boolean verified;
  }

  public static Result overwrite(
      Access f,
      long expected,
      Patterns.Method method,
      boolean verify,
      Guard guard,
      Progress progress)
      throws Exception {
    if (expected < 0 || f.size() != expected)
      throw new IOException("File size changed; review selection again");
    byte[] buf = new byte[131072], check = new byte[131072];
    SecureRandom rng = new SecureRandom();
    int[] sequence = Patterns.sequence(method, rng);
    Result result = new Result();
    try {
      for (int pass = 0; pass < method.passes(); pass++) {
        long position = 0;
        while (position < expected) {
          guard.check();
          int n = (int) Math.min(buf.length, expected - position);
          Patterns.fill(buf, n, sequence[pass], rng, position);
          int written = 0;
          while (written < n) {
            guard.check();
            int w = f.write(buf, written, n - written, position + written);
            if (w <= 0) throw new IOException("Storage write made no progress");
            if (w > n - written) throw new IOException("Storage returned an invalid write count");
            written += w;
            result.bytes += w;
            // Report confirmed writes before any later flush/read can fail or be cancelled.
            progress.update(result.bytes, pass + 1, method.passes(), "Overwriting");
          }
          if (verify) {
            f.sync();
            int read = 0;
            while (read < n) {
              guard.check();
              int got = f.read(check, read, n - read, position + read);
              if (got <= 0) throw new IOException("Verification read incomplete");
              if (got > n - read) throw new IOException("Storage returned an invalid read count");
              read += got;
            }
            for (int i = 0; i < n; i++)
              if (check[i] != buf[i])
                throw new IOException("Read-back did not match written bytes");
          }
          position += n;
          progress.update(
              result.bytes,
              pass + 1,
              method.passes(),
              verify ? "Writing and checking" : "Overwriting");
        }
        f.sync();
        if (f.size() != expected) throw new IOException("File changed during overwrite");
      }
      guard.check();
      result.verified = verify && method.passes() > 0;
      return result;
    } finally {
      Arrays.fill(buf, (byte) 0);
      Arrays.fill(check, (byte) 0);
    }
  }

  public static final class FileAccess implements Access {
    private final RandomAccessFile f;

    public FileAccess(File path) throws IOException {
      f = new RandomAccessFile(path, "rw");
    }

    public long size() throws IOException {
      return f.length();
    }

    public int read(byte[] b, int o, int n, long p) throws IOException {
      f.seek(p);
      return f.read(b, o, n);
    }

    public int write(byte[] b, int o, int n, long p) throws IOException {
      f.seek(p);
      f.write(b, o, n);
      return n;
    }

    public void sync() throws IOException {
      f.getFD().sync();
    }

    public void close() throws IOException {
      f.close();
    }
  }
}
