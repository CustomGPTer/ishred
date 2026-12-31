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
    return new SimpleDateFormat(Str.t(R.string.date_time_pattern), Str.locale())
        .format(new Date(ms));
  }

  public static String summary(JSONObject report) {
    return summary(report, Integer.MAX_VALUE);
  }

  public static String summary(JSONObject report, int most) {
    JSONObject p = payload(report);
    StringBuilder b = new StringBuilder();
    line(b, R.string.report_heading);
    b.append("\n");
    line(b, R.string.report_status, Words.show(p.optString("status")));
    line(b, R.string.report_started, date(p.optLong("started")));
    line(b, R.string.report_finished, date(p.optLong("finished")));
    line(b, R.string.report_scope, Words.show(p.optString("scope")));
    line(b, R.string.report_method, Words.show(p.optString("method")));
    line(b, R.string.report_passes, p.optInt("passes"));
    line(b, R.string.report_completed, p.optInt("completed"));
    if (p.has("foldersRemoved")) line(b, R.string.report_folders, p.optInt("foldersRemoved"));
    line(b, R.string.report_attention, p.optInt("failed"));
    line(b, R.string.report_unprocessed, p.optInt("remaining"));
    line(b, R.string.report_bytes, p.optLong("bytesWritten"));
    if (p.has("namesScrambled")) line(b, R.string.report_scrambled, p.optInt("namesScrambled"));
    line(
        b,
        R.string.report_signature,
        Str.t(
            PrivateState.valid(report)
                ? R.string.report_signature_valid
                : R.string.report_signature_unverified));
    if (p.has("reason")) {
      b.append("\n");
      line(b, R.string.report_note, Words.reason(p.optString("reason")));
    }
    if (p.has("journalNote")) {
      b.append("\n");
      line(b, R.string.report_note, Words.show(p.optString("journalNote")));
    }
    if (p.has("historyNote")) {
      b.append("\n");
      line(b, R.string.report_history, Words.show(p.optString("historyNote")));
    }
    JSONArray entries = p.optJSONArray("entries");
    if (entries != null)
      for (int i = 0; i < Math.min(most, entries.length()); i++) {
        JSONObject e = entries.optJSONObject(i);
        if (e == null) continue;
        b.append("\n")
            .append(
                e.has("name")
                    ? e.optString("name")
                    : Str.f(R.string.report_item, e.optInt("item", i + 1)))
            .append(" · ")
            .append(Words.show(e.optString("status", e.optString("cleanup"))))
            .append("\n");
        if (e.has("location")) b.append(e.optString("location")).append("\n");
        if (e.has("reason")) b.append(Words.show(e.optString("reason"))).append("\n");
        if (e.has("readBack"))
          line(b, R.string.report_read_back, Words.show(e.optString("readBack")));
      }
    if (entries != null && entries.length() > most)
      b.append("\n")
          .append(
              Str.q(
                  R.plurals.report_more, entries.length() - most, Str.n(entries.length() - most)))
          .append("\n");
    return b.append("\n")
        .append(Str.t(R.string.limitations))
        .append("\n\n")
        .append(Str.t(R.string.report_statement))
        .append("\n\n© Jonathan Jackson · IShred")
        .append(p.optString("appVersion").isEmpty() ? "" : " " + p.optString("appVersion"))
        .toString();
  }

  private static void line(StringBuilder b, int id, Object... values) {
    b.append(values.length == 0 ? Str.t(id) : Str.f(id, values)).append("\n");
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
        c.drawText(Str.t(R.string.report_pdf_heading), 40, 42, header);
        int y = 95;
        while (at < lines.size() && y < 785) {
          c.drawText(lines.get(at++), 40, y, paint);
          y += 15;
        }
        c.drawText(Str.f(R.string.report_pdf_page, pageNum - 1), 40, 820, paint);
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
          // Chinese has no spaces between words, so a line may end after any character but these.
          if (Character.isIdeographic(paragraph.codePointAt(end))) space = -1;
          else if ("，。；：、！？”）".indexOf(paragraph.charAt(end)) >= 0) space = end - 1;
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
