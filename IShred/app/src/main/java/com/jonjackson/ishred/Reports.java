// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

public final class Reports {
  /** A long report is cut to this many items on screen. Exports always hold them all. */
  static final int SCREEN_ITEMS = 200;

  /** The installed version name, so About, reports and exports always match the APK. */
  public static String appVersion(android.content.Context c) {
    try {
      String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
      return v == null || v.isEmpty() ? "unknown" : v;
    } catch (Exception e) {
      return "unknown";
    }
  }

  public static JSONObject payload(JSONObject report) {
    try {
      return new JSONObject(report.getString("payload"));
    } catch (Exception e) {
      return new JSONObject();
    }
  }

  public static String date(long ms) {
    return new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.UK).format(new Date(ms));
  }

  public static String summary(JSONObject report) {
    return summary(report, Integer.MAX_VALUE);
  }

  public static String summary(JSONObject report, int most) {
    JSONObject p = payload(report);
    StringBuilder b = new StringBuilder();
    b.append("IShred operation report\n\n")
        .append("Status: ")
        .append(p.optString("status"))
        .append("\nStarted: ")
        .append(date(p.optLong("started")))
        .append("\nFinished: ")
        .append(date(p.optLong("finished")))
        .append("\nScope: ")
        .append(p.optString("scope"))
        .append("\nMethod: ")
        .append(p.optString("method"))
        .append("\nPasses: ")
        .append(p.optInt("passes"))
        .append("\nCompleted: ")
        .append(p.optInt("completed"))
        .append(p.has("foldersRemoved") ? "\nEmpty folders removed: " + p.optInt("foldersRemoved") : "")
        .append("\nNeeds attention: ")
        .append(p.optInt("failed"))
        .append("\nUnprocessed: ")
        .append(p.optInt("remaining"))
        .append("\nBytes written: ")
        .append(p.optLong("bytesWritten"))
        .append(
            p.has("namesScrambled")
                ? "\nNames scrambled before deletion: " + p.optInt("namesScrambled")
                : "")
        .append("\nSignature: ")
        .append(PrivateState.valid(report) ? "Valid for the embedded signing key" : "Not verified")
        .append("\n");
    if (p.has("reason")) b.append("\nNote: ").append(p.optString("reason")).append("\n");
    if (p.has("journalNote"))
      b.append("\nNote: ").append(p.optString("journalNote")).append("\n");
    if (p.has("historyNote"))
      b.append("\nHistory: ").append(p.optString("historyNote")).append("\n");
    JSONArray entries = p.optJSONArray("entries");
    if (entries != null)
      for (int i = 0; i < Math.min(most, entries.length()); i++) {
        JSONObject e = entries.optJSONObject(i);
        if (e == null) continue;
        b.append("\n")
            .append(e.optString("name", "Item " + e.optInt("item", i + 1)))
            .append(" · ")
            .append(e.optString("status", e.optString("cleanup")))
            .append("\n");
        if (e.has("location")) b.append(e.optString("location")).append("\n");
        if (e.has("reason")) b.append(e.optString("reason")).append("\n");
        if (e.has("readBack")) b.append("Read-back: ").append(e.optString("readBack")).append("\n");
      }
    if (entries != null && entries.length() > most)
      b.append("\n")
          .append(String.format(Locale.UK, "%,d", entries.length() - most))
          .append(" more items. Export the report to see them all.\n");
    return b.append("\n")
        .append(Storage.limitations())
        .append(
            "\n\n"
                + "This report records an app operation. It is not independent certification, proof"
                + " of physical flash sanitisation, or a guarantee about backups. The JSON export"
                + " contains the signed payload and public key for verification.\n\n"
                + "© Jonathan Jackson · IShred"
                + (p.optString("appVersion").isEmpty() ? "" : " " + p.optString("appVersion")))
        .toString();
  }

  public static void pdf(JSONObject report, OutputStream output) throws Exception {
    PdfDocument document = new PdfDocument();
    try {
      Paint paint = new Paint(3);
      paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
      paint.setTextSize(10);
      paint.setColor(Color.rgb(30, 45, 47));
      List<String> lines = wrap(summary(report), paint, 490);
      int at = 0, pageNum = 1;
      do {
        PdfDocument.Page page =
            document.startPage(new PdfDocument.PageInfo.Builder(595, 842, pageNum++).create());
        Canvas c = page.getCanvas();
        Paint header = new Paint(3);
        header.setColor(Color.rgb(15, 60, 46));
        c.drawRect(0, 0, 595, 65, header);
        header.setColor(Color.WHITE);
        header.setTextSize(22);
        header.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        c.drawText("IShred / Operation record", 40, 42, header);
        int y = 95;
        while (at < lines.size() && y < 785) {
          c.drawText(lines.get(at++), 40, y, paint);
          y += 15;
        }
        c.drawText("Page " + (pageNum - 1) + " · Local operation record", 40, 820, paint);
        document.finishPage(page);
      } while (at < lines.size());
      document.writeTo(output);
    } finally {
      document.close();
    }
  }

  static List<String> wrap(String text, Paint paint, float width) {
    if (width <= 0) throw new IllegalArgumentException("Page text width must be positive");
    List<String> out = new ArrayList<>();
    for (String paragraph : text.split("\n", -1)) {
      if (paragraph.isEmpty()) {
        out.add("");
        continue;
      }
      int at = 0;
      while (at < paragraph.length()) {
        int count = paint.breakText(paragraph.substring(at), true, width, null);
        if (count <= 0) count = Character.charCount(paragraph.codePointAt(at));
        int end = Math.min(paragraph.length(), at + count);
        if (end < paragraph.length()) {
          int space = paragraph.lastIndexOf(' ', end);
          if (space > at) end = space;
          if (end > at
              && Character.isHighSurrogate(paragraph.charAt(end - 1))
              && Character.isLowSurrogate(paragraph.charAt(end))) end--;
        }
        if (end <= at) end = at + Character.charCount(paragraph.codePointAt(at));
        out.add(paragraph.substring(at, end));
        at = end;
        while (at < paragraph.length() && paragraph.charAt(at) == ' ') at++;
      }
    }
    return out;
  }
}
