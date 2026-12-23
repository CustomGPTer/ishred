// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

public final class CoreTests {
  static int tests = 0;

  static void check(boolean value, String name) {
    if (!value) throw new AssertionError(name);
    tests++;
  }

  static class Memory implements EraseCore.Access {
    byte[] data;
    int limit = 7919;
    boolean corrupt = false, noProgress = false;
    int writes = 0;

    Memory(int size) {
      data = new byte[size];
      Arrays.fill(data, (byte) 0x41);
    }

    public long size() {
      return data.length;
    }

    public int read(byte[] b, int o, int n, long p) throws IOException {
      int len = Math.min(n, Math.min(limit, data.length - (int) p));
      if (len == 0) return -1;
      System.arraycopy(data, (int) p, b, o, len);
      if (corrupt) b[o] ^= 1;
      return len;
    }

    public int write(byte[] b, int o, int n, long p) throws IOException {
      if (noProgress) return 0;
      int len = Math.min(n, limit);
      System.arraycopy(b, o, data, (int) p, len);
      writes++;
      return len;
    }

    public void sync() {}

    public void close() {}
  }

  public static void main(String[] args) throws Exception {
    for (String id :
        new String[] {
          "zero", "ones", "complement", "three", "seven", "random", "custom:2", "gutmann"
        }) {
      Memory m = new Memory(300003);
      List<Long> counts = new ArrayList<>();
      Patterns.Method method = Patterns.resolve(id);
      EraseCore.Result r =
          EraseCore.overwrite(
              m, m.data.length, method, true, () -> {}, (b, k, p, ps, s) -> counts.add(b));
      check(r.bytes == (long) m.data.length * method.passes(), id + " exact writes");
      check(r.verified, id + " verified");
      check(counts.get(counts.size() - 1) == r.bytes, id + " progress exact");
      for (int n = 1; n < counts.size(); n++)
        check(counts.get(n) >= counts.get(n - 1), id + " monotonic");
      if (id.equals("zero")) for (byte b : m.data) if (b != 0) throw new AssertionError("not zero");
      if (id.equals("ones"))
        for (byte b : m.data) if (b != (byte) 255) throw new AssertionError("not ones");
      if (id.equals("random"))
        check(Arrays.stream(toInts(m.data)).distinct().count() > 200, "random has varied values");
    }
    Memory empty = new Memory(0);
    check(
        EraseCore.overwrite(empty, 0, Patterns.get("zero"), true, () -> {}, (w, k, p, n, t) -> {})
                .bytes
            == 0,
        "empty file");
    Memory corrupt = new Memory(4096);
    corrupt.corrupt = true;
    boolean rejected = false;
    try {
      EraseCore.overwrite(corrupt, 4096, Patterns.get("zero"), true, () -> {}, (w, k, p, n, t) -> {});
    } catch (IOException expected) {
      rejected = true;
    }
    check(rejected, "read-back corruption rejected");
    Memory noWrite = new Memory(100);
    noWrite.noProgress = true;
    rejected = false;
    try {
      EraseCore.overwrite(noWrite, 100, Patterns.get("random"), true, () -> {}, (w, k, p, n, t) -> {});
    } catch (IOException expected) {
      rejected = true;
    }
    check(rejected, "zero-progress write rejected");
    Memory changed = new Memory(99);
    rejected = false;
    try {
      EraseCore.overwrite(changed, 100, Patterns.get("random"), true, () -> {}, (w, k, p, n, t) -> {});
    } catch (IOException expected) {
      rejected = true;
    }
    check(rejected && changed.writes == 0, "changed size stops before writes");
    Memory stop = new Memory(600000);
    final int[] guard = {0};
    rejected = false;
    try {
      EraseCore.overwrite(
          stop,
          stop.data.length,
          Patterns.get("random"),
          true,
          () -> {
            if (++guard[0] > 4) throw new EraseCore.Cancelled();
          },
          (w, k, p, n, t) -> {});
    } catch (EraseCore.Cancelled expected) {
      rejected = true;
    }
    check(rejected, "cancellation propagates");
    check(stop.data[stop.data.length - 1] == 0x41, "unreached tail untouched");
    for (int n : new int[] {-1, 0, 51, Integer.MAX_VALUE}) {
      rejected = false;
      try {
        Patterns.custom(n);
      } catch (IllegalArgumentException expected) {
        rejected = true;
      }
      check(rejected, "custom bound " + n);
    }
    Patterns.Method sequence = Patterns.parseSequence("FF,00,R,000011");
    check(sequence.passes() == 4, "custom sequence parsed");
    byte[] triple = new byte[7];
    Patterns.fill(triple, triple.length, sequence.sequence[3], new SecureRandom(), 2);
    check(
        Arrays.equals(triple, new byte[] {17, 0, 0, 17, 0, 0, 17}),
        "triple pattern continuous across offsets including leading zeros");
    int[] order = Patterns.sequence(Patterns.get("gutmann"), new SecureRandom());
    check(order.length == 35, "Gutmann 35 passes");
    int randomPasses = 0;
    for (int pattern : order) if (pattern < 0) randomPasses++;
    check(randomPasses == 8, "Gutmann eight random passes");
    for (String pattern : new String[] {"", "R,,FF", "FFFF", "ZZ", "RANDOM"}) {
      rejected = false;
      try {
        Patterns.parseSequence(pattern);
      } catch (IllegalArgumentException expected) {
        rejected = true;
      }
      check(rejected, "bad pattern rejected " + pattern);
    }
    Memory delete = new Memory(500);
    check(
        EraseCore.overwrite(
                        delete, 500, Patterns.get("delete"), false, () -> {}, (w, k, p, n, t) -> {})
                    .bytes
                == 0
            && delete.writes == 0,
        "delete method does not overwrite");
    Path temp = Files.createTempFile("ishred-disposable-test-", ".bin");
    try {
      Files.write(temp, "DISPOSABLE TEST CONTENT".getBytes("UTF-8"));
      long length = Files.size(temp);
      try (EraseCore.FileAccess access = new EraseCore.FileAccess(temp.toFile())) {
        EraseCore.overwrite(
            access, length, Patterns.get("zero"), true, () -> {}, (w, k, p, n, t) -> {});
      }
      for (byte b : Files.readAllBytes(temp))
        if (b != 0) throw new AssertionError("disk content not zero");
      check(Files.size(temp) == length, "real file preserved length and overwritten");
    } finally {
      Files.deleteIfExists(temp);
    }
    Memory mismatch = new Memory(300003);
    mismatch.corrupt = true;
    final long[] observed = {0};
    rejected = false;
    try {
      EraseCore.overwrite(
          mismatch,
          mismatch.size(),
          Patterns.get("ones"),
          true,
          () -> {},
          (b, k, p, ps, t) -> observed[0] = b);
    } catch (IOException expected) {
      rejected = true;
    }
    check(
        rejected && observed[0] == 300003,
        "verification failure still reports every confirmed write");
    Memory halted = new Memory(300003);
    halted.corrupt = true;
    observed[0] = 0;
    rejected = false;
    try {
      EraseCore.overwrite(
          halted,
          halted.size(),
          Patterns.parseSequence("00,FF"),
          true,
          () -> {},
          (b, k, p, ps, t) -> observed[0] = b);
    } catch (IOException expected) {
      rejected = true;
    }
    check(
        rejected && observed[0] == 300003 && halted.data[0] == 0 && halted.data[300002] == 0,
        "verification failure in one pass stops the next pass from starting");

    Memory partial =
        new Memory(20) {
          @Override
          public int write(byte[] b, int o, int n, long p) throws IOException {
            if (writes >= 1) throw new IOException("Injected write failure");
            return super.write(b, o, n, p);
          }
        };
    partial.limit = 7;
    observed[0] = 0;
    rejected = false;
    try {
      EraseCore.overwrite(
          partial, 20, Patterns.get("zero"), true, () -> {}, (b, k, p, ps, t) -> observed[0] = b);
    } catch (IOException expected) {
      rejected = true;
    }
    check(rejected && observed[0] == 7, "partial-buffer failure reports exact short-write count");
    check(
        partial.data[6] == 0 && partial.data[7] == 0x41,
        "partial-buffer failure does not touch the remaining bytes");

    Memory stopDuringRead =
        new Memory(21) {
          @Override
          public int read(byte[] b, int o, int n, long p) throws IOException {
            throw new EraseCore.Cancelled();
          }
        };
    observed[0] = 0;
    rejected = false;
    try {
      EraseCore.overwrite(
          stopDuringRead,
          21,
          Patterns.get("zero"),
          true,
          () -> {},
          (b, k, p, ps, t) -> observed[0] = b);
    } catch (EraseCore.Cancelled expected) {
      rejected = true;
    }
    check(
        rejected && observed[0] == 21,
        "stopping during verification preserves the actual written count");

    // Read-back starts only once the whole pass is written and flushed, and covers every byte.
    for (int passes = 1; passes <= 3; passes++) {
      List<String> events = new ArrayList<>();
      Memory traced =
          new Memory(400000) {
            @Override
            public int write(byte[] b, int o, int n, long p) throws IOException {
              events.add("write");
              return super.write(b, o, n, p);
            }

            @Override
            public int read(byte[] b, int o, int n, long p) throws IOException {
              events.add("read");
              return super.read(b, o, n, p);
            }

            @Override
            public void sync() {
              events.add("sync");
            }
          };
      EraseCore.Result r =
          EraseCore.overwrite(
              traced,
              400000,
              Patterns.custom(passes),
              true,
              () -> {},
              (w, k, p, n, t) -> {});
      StringBuilder steps = new StringBuilder();
      for (int n = 0; n < events.size(); n++)
        if (n == 0 || !events.get(n).equals(events.get(n - 1))) steps.append(events.get(n)).append(' ');
      StringBuilder expected = new StringBuilder();
      for (int n = 0; n < passes; n++) expected.append("write sync read ");
      check(steps.toString().equals(expected.toString()), "one flush, then read back, per pass");
      check(r.checked == 400000L * passes, "read-back covers every byte of every pass");
    }
    // A byte that changes after it was written is caught wherever it is in the file.
    for (int at : new int[] {0, 131071, 131072, 299999}) {
      Memory late =
          new Memory(300000) {
            @Override
            public void sync() {
              data[at] ^= 1;
            }
          };
      rejected = false;
      try {
        EraseCore.overwrite(
            late, 300000, Patterns.get("random"), true, () -> {}, (w, k, p, n, t) -> {});
      } catch (IOException expected) {
        rejected = true;
      }
      check(rejected, "a single wrong byte is caught at " + at);
    }

    System.out.println(
        "PASS: "
            + tests
            + " core assertions. Only synthetic memory and disposable temporary files were used.");
  }

  private static int[] toInts(byte[] a) {
    int[] n = new int[a.length];
    for (int i = 0; i < a.length; i++) n[i] = a[i] & 255;
    return n;
  }
}
