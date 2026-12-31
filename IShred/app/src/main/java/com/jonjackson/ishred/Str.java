// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;
import java.util.Locale;

/** On-screen text, read from res/values/strings.xml in the phone's language or the one chosen in the app. */
public final class Str {
  /** Where the choice is kept, in the encrypted settings: "" for automatic, or a tag from LANGUAGES. */
  static final String KEY = "language";

  private static volatile Context app, fixed, english;
  private static volatile String fixedTag = "", chosen;

  /** Languages the app has text for, in the order shown. Keep res/xml/locales_config.xml in step. */
  static final String[] LANGUAGES = {
    "en", "zh-CN", "de", "es", "fr", "it", "pt-BR", "ru", "tr", "hi", "id"
  };

  /** Each language's name written in that language, matching LANGUAGES. */
  private static final String[] NAMES = {
    "English",
    "简体中文",
    "Deutsch",
    "Español",
    "Français",
    "Italiano",
    "Português (Brasil)",
    "Русский",
    "Türkçe",
    "हिन्दी",
    "Bahasa Indonesia"
  };

  private Str() {}

  /** Called first by the screen, the service and the reminder, because the app has no class of its own. */
  public static void init(Context c) {
    Context whole = c.getApplicationContext();
    if (whole == null) whole = c;
    if (whole == app) return;
    app = whole;
    fixed = english = null;
  }

  public static String t(int id) {
    return context().getString(id);
  }

  public static String f(int id, Object... args) {
    return context().getString(id, args);
  }

  /** Counted text, with the right plural form for the language. */
  public static String q(int id, int n, Object... args) {
    // On a phone set to a language without a translation, English text still counts in English.
    return (isEnglish() ? english() : context()).getResources().getQuantityString(id, n, args);
  }

  /** The language of the text being shown, such as "de". */
  static String code() {
    return t(R.string.language_code);
  }

  private static boolean isEnglish() {
    return code().equals("en");
  }

  /** How numbers and dates are written beside the text. */
  static Locale locale() {
    return isEnglish() ? Locale.UK : Locale.forLanguageTag(code());
  }

  /** A whole number with its thousands marked. */
  static String n(long value) {
    return String.format(locale(), "%,d", value);
  }

  /** Space between capitals. Devanagari letters are joined, so Hindi has none. */
  static float spacing(float normal) {
    return code().equals("hi") ? 0 : normal;
  }

  /** The in-app choice: "" follows the phone (and Android's App languages); a tag fixes the language. */
  public static String language() {
    String tag = chosen;
    if (tag != null) return tag;
    PrivateState state = PrivateState.get(app);
    if (state.blocked()) return "";
    tag = "";
    for (String l : LANGUAGES) if (l.equals(state.s(KEY, ""))) tag = l;
    chosen = tag;
    return tag;
  }

  /** Reads the choice again, after it was saved or when a screen opens. */
  static void reread() {
    chosen = null;
  }

  /** The name shown in Settings, written in its own language. */
  public static String name(String tag) {
    for (int i = 0; i < LANGUAGES.length; i++) if (LANGUAGES[i].equals(tag)) return NAMES[i];
    return t(R.string.language_automatic);
  }

  /** Call from attachBaseContext so a screen, its dialogs and its layouts all use the chosen language. */
  public static void apply(Activity a) {
    reread();
    String tag = language();
    if (!tag.isEmpty()) a.applyOverrideConfiguration(only(tag));
  }

  private static Configuration only(String tag) {
    Configuration c = new Configuration();
    c.setLocales(LocaleList.forLanguageTags(tag));
    return c;
  }

  /** The app's own English text, which is also what reports and settings are saved in. */
  static Context english() {
    Context c = english;
    if (c == null) english = c = app.createConfigurationContext(only("en"));
    return c;
  }

  /** The app's context in the language being shown. */
  public static Context context() {
    String tag = language();
    if (tag.isEmpty()) return app;
    Context c = fixed;
    if (c == null || !tag.equals(fixedTag)) {
      c = app.createConfigurationContext(only(tag));
      fixed = c;
      fixedTag = tag;
    }
    return c;
  }
}
