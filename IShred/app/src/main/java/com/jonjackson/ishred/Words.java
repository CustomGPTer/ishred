// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.content.Context;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the engine's own words into the language on screen. Erasing, saved reports and exported
 * JSON always use the English, so that they never depend on the language and old records still
 * read. Text that is not known here is shown as it is.
 */
final class Words {
  /** Methods, stages, results, reasons and notes that the engine sets, throws or saves. */
  private static final int[] KNOWN = {
    // Patterns
    R.string.method_random,
    R.string.method_random_about,
    R.string.method_zero,
    R.string.method_zero_about,
    R.string.method_ones,
    R.string.method_ones_about,
    R.string.method_complement,
    R.string.method_complement_about,
    R.string.method_three,
    R.string.method_three_about,
    R.string.method_seven,
    R.string.method_seven_about,
    R.string.method_gutmann,
    R.string.method_gutmann_about,
    R.string.method_delete,
    R.string.method_delete_about,
    R.string.method_custom_about,
    R.string.pattern_choose_passes,
    R.string.pattern_use_passes,
    R.string.pattern_use_hex,
    // Stages and results
    R.string.stage_ready,
    R.string.stage_queued,
    R.string.stage_preparing,
    R.string.stage_not_started,
    R.string.stage_overwriting,
    R.string.stage_checking,
    R.string.stage_deleting,
    R.string.stage_free_space,
    R.string.status_completed,
    R.string.status_issues,
    R.string.status_stopped,
    R.string.status_attention,
    R.string.status_interrupted,
    R.string.status_operation,
    R.string.scope_free_space,
    R.string.scope_selected,
    R.string.method_not_recorded,
    // One line for each item in a report
    R.string.entry_folder_removed,
    R.string.entry_folder_kept,
    R.string.entry_overwritten,
    R.string.entry_deleted_only,
    R.string.entry_stopped_partly,
    R.string.entry_stopped_before,
    R.string.entry_failed_partly,
    R.string.entry_not_processed,
    R.string.entry_temporary_removed,
    R.string.entry_temporary_left,
    R.string.read_back_matched,
    R.string.read_back_not_requested,
    R.string.read_back_not_applicable,
    // Why a session or an item ended
    R.string.reason_stopped_by_you,
    R.string.reason_no_foreground,
    R.string.reason_time_limit,
    R.string.reason_phone_hot,
    R.string.reason_battery_hot,
    R.string.reason_battery_low,
    R.string.reason_metadata,
    R.string.reason_no_report,
    R.string.reason_report_not_saved,
    R.string.reason_operation_failed,
    R.string.reason_access_failed,
    R.string.reason_no_volume,
    R.string.reason_bad_volume,
    R.string.reason_no_margin,
    R.string.reason_no_working_area,
    R.string.reason_no_free_space,
    R.string.reason_temporary_left,
    R.string.reason_android_stopped,
    R.string.reason_size_changed,
    R.string.reason_no_progress,
    R.string.reason_write_count,
    R.string.reason_changed_overwriting,
    R.string.reason_read_incomplete,
    R.string.reason_read_count,
    R.string.reason_no_match,
    R.string.reason_interrupted,
    R.string.note_journal,
    R.string.note_history,
    // Storage
    R.string.storage_links_document,
    R.string.storage_links_path,
    R.string.storage_outside_volume,
    R.string.storage_protected,
    R.string.storage_unchecked,
    R.string.storage_not_local,
    R.string.storage_cannot_read,
    R.string.storage_no_delete,
    R.string.storage_no_identity,
    R.string.storage_not_seekable,
    R.string.storage_nesting,
    R.string.storage_cannot_list_folder,
    R.string.storage_too_many,
    R.string.storage_protected_location,
    R.string.storage_item_changed,
    R.string.storage_item_identity,
    R.string.storage_not_empty,
    R.string.storage_not_deleted,
    R.string.storage_document_folder,
    R.string.storage_identity_unknown,
    R.string.storage_file_identity,
    R.string.storage_not_confirmed,
    R.string.storage_cannot_open,
    R.string.storage_not_seekable_open,
    R.string.storage_identity_changed,
    R.string.storage_hard_links,
    R.string.storage_size_changed,
    R.string.storage_review_only,
  };

  /** The same, with a name or a number inside. */
  private static final int[] WITH_VALUES = {
    R.string.method_pattern_about,
    R.string.reason_refused,
    R.string.storage_link_named,
    R.string.storage_special_named,
    R.string.storage_same_file,
    R.string.storage_fewer,
    R.string.storage_protected_named,
    R.string.storage_cannot_list,
  };

  /** Method names that count passes. */
  private static final int[] COUNTED = {
    R.plurals.method_custom_passes, R.plurals.method_pattern_passes
  };

  private static volatile Map<String, Integer> known;
  private static volatile Pattern[] patterns, counts;

  private Words() {}

  private static void load() {
    Context c = Str.english();
    Pattern[] p = new Pattern[WITH_VALUES.length], n = new Pattern[COUNTED.length];
    for (int i = 0; i < p.length; i++) p[i] = pattern(c.getString(WITH_VALUES[i]));
    for (int i = 0; i < n.length; i++)
      n[i] = pattern(c.getResources().getQuantityText(COUNTED[i], 2).toString());
    patterns = p;
    counts = n;
    Map<String, Integer> all = new HashMap<>();
    for (int id : KNOWN) all.put(c.getString(id), id);
    known = all;
  }

  /** "Cannot list %1$s" becomes a pattern that finds the name. */
  private static Pattern pattern(String format) {
    StringBuilder b = new StringBuilder();
    for (String part : format.split("%[0-9]\\$[sd]", -1))
      b.append(b.length() == 0 ? "" : "(.*)").append(Pattern.quote(part));
    return Pattern.compile(b.toString(), Pattern.DOTALL);
  }

  /** The engine's English in the language on screen. */
  static String show(String english) {
    if (english == null || english.isEmpty()) return english;
    if (known == null) load();
    Integer id = known.get(english);
    if (id != null) return Str.t(id);
    for (int i = 0; i < counts.length; i++) {
      Matcher m = counts[i].matcher(english);
      if (m.matches() && m.group(1).matches("[0-9]{1,4}")) {
        int n = Integer.parseInt(m.group(1));
        return Str.q(COUNTED[i], n, n);
      }
    }
    for (int i = 0; i < patterns.length; i++) {
      Matcher m = patterns[i].matcher(english);
      if (!m.matches()) continue;
      Object[] values = new Object[m.groupCount()];
      for (int v = 0; v < values.length; v++) values[v] = m.group(v + 1);
      return Str.f(WITH_VALUES[i], values);
    }
    return english;
  }

  /** A reason can have a second sentence about the report added to its end. */
  static String reason(String english) {
    for (int id : new int[] {R.string.reason_no_report, R.string.reason_report_not_saved}) {
      String last = Str.english().getString(id);
      if (english.endsWith(" " + last))
        return join(
            reason(english.substring(0, english.length() - last.length() - 1)), Str.t(id));
    }
    return show(english);
  }

  /** Two sentences, with a space between them where the language uses one. */
  static String join(String first, String second) {
    return first + (Str.code().equals("zh") ? "" : " ") + second;
  }

  /** The word that confirms a deletion: the one shown on screen, or the English one. */
  static boolean typed(CharSequence text, int word, String english) {
    String s = text.toString().trim();
    return s.equals(english) || plain(s).equals(plain(Str.t(word)));
  }

  /** One spelling for letters that keyboards write in two ways. */
  private static String plain(String s) {
    return Normalizer.normalize(s, Normalizer.Form.NFC).replace('İ', 'I');
  }
}
