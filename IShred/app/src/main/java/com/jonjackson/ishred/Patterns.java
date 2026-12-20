// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import java.security.SecureRandom;
import java.util.*;

/** Explicit overwrite sequences, never a claim of certified device sanitisation. */
public final class Patterns {
  public static final class Method {
    public final String id, name, description;
    public final int[] sequence;

    Method(String id, String name, String description, int... sequence) {
      this.id = id;
      this.name = name;
      this.description = description;
      this.sequence = sequence;
    }

    public int passes() {
      return sequence.length;
    }
  }

  public static final List<Method> ALL =
      Collections.unmodifiableList(
          Arrays.asList(
              new Method(
                  "random",
                  "Random overwrite",
                  "One cryptographically random pass. Best-effort overwrite of accessible file"
                      + " bytes.",
                  -1),
              new Method("zero", "Zero overwrite", "One pass of 0x00.", 0),
              new Method("ones", "One overwrite", "One pass of 0xFF.", 255),
              new Method("complement", "Complementary overwrite", "0xFF followed by 0x00.", 255, 0),
              new Method(
                  "three",
                  "Three-pass overwrite",
                  "0x00, 0xFF, then cryptographically random data.",
                  0,
                  255,
                  -1),
              new Method(
                  "seven",
                  "Seven-pass overwrite",
                  "Three complementary pairs, then random data. More writes do not overcome flash"
                      + " limitations.",
                  0,
                  255,
                  0,
                  255,
                  0,
                  255,
                  -1),
              new Method(
                  "gutmann",
                  "Gutmann legacy patterns",
                  "Historical 35-pass magnetic-media pattern set, including randomised middle-pass"
                      + " order. Not recommended for phone flash; no sanitisation certification.",
                  gutmann()),
              new Method(
                  "delete",
                  "Delete only",
                  "Remove selected items without overwriting. No recoverability guarantee.")));

  public static Method get(String id) {
    for (Method m : ALL) if (m.id.equals(id)) return m;
    throw new IllegalArgumentException("Unknown overwrite method");
  }

  public static Method custom(int passes) {
    if (passes < 1 || passes > 50) throw new IllegalArgumentException("Choose 1–50 passes");
    int[] s = new int[passes];
    Arrays.fill(s, -1);
    return new Method(
        "custom:" + passes,
        "Custom random · " + passes + " passes",
        "Each pass uses fresh random bytes. Extra writes do not bypass flash limitations.",
        s);
  }

  public static Method parseSequence(String input) {
    String normal = input.toUpperCase(Locale.ROOT).replace(" ", "").replace("0X", "");
    String[] tokens = normal.split(",", -1);
    if (tokens.length < 1 || tokens.length > 50)
      throw new IllegalArgumentException("Use 1–50 passes");
    int[] s = new int[tokens.length];
    for (int n = 0; n < tokens.length; n++) {
      String t = tokens[n];
      if (t.equals("R")) s[n] = -1;
      else if (t.matches("[0-9A-F]{2}")) s[n] = Integer.parseInt(t, 16);
      else if (t.matches("[0-9A-F]{6}")) s[n] = 0x1000000 | Integer.parseInt(t, 16);
      else
        throw new IllegalArgumentException(
            "Use R, two-digit hex bytes, or six-digit hex triples, separated by commas");
    }
    return new Method(
        "sequence:" + normal,
        "Custom pattern · " + tokens.length + " passes",
        normal + ". Explicit overwrite sequence; no standards certification.",
        s);
  }

  public static Method resolve(String id) {
    if (id.startsWith("sequence:")) return parseSequence(id.substring(9));
    return id.startsWith("custom:") ? custom(Integer.parseInt(id.substring(7))) : get(id);
  }

  private static int[] gutmann() {
    int[] s = new int[35];
    Arrays.fill(s, -1);
    s[4] = 0x55;
    s[5] = 0xAA;
    s[6] = 0x924924;
    s[7] = 0x492492;
    s[8] = 0x249249;
    for (int n = 0; n < 16; n++) s[9 + n] = n * 17;
    s[25] = 0x924924;
    s[26] = 0x492492;
    s[27] = 0x249249;
    s[28] = 0x6DB6DB;
    s[29] = 0xB6DB6D;
    s[30] = 0xDB6DB6;
    return s;
  }

  public static int[] sequence(Method m, SecureRandom random) {
    int[] s = m.sequence.clone();
    if (m.id.equals("gutmann"))
      for (int n = 30; n > 4; n--) {
        int other = 4 + random.nextInt(n - 3);
        int v = s[n];
        s[n] = s[other];
        s[other] = v;
      }
    return s;
  }

  public static void fill(byte[] buf, int len, int pattern, SecureRandom random) {
    fill(buf, len, pattern, random, 0);
  }

  public static void fill(byte[] buf, int len, int pattern, SecureRandom random, long position) {
    if (pattern < 0) {
      random.nextBytes(buf);
    } else if (pattern > 255) {
      for (int n = 0; n < len; n++)
        buf[n] = (byte) (pattern >> (8 * (2 - (int) ((position + n) % 3))));
    } else Arrays.fill(buf, 0, len, (byte) pattern);
  }
}
