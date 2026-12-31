// SPDX-License-Identifier: GPL-3.0-only
// IShred – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package com.jonjackson.ishred;

import static org.junit.Assert.*;

import android.app.*;
import android.content.Context;
import java.security.Security;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

/** The language only changes what is shown. What is saved, compared and erased stays the same. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 35}, qualifiers = "w360dp-h780dp-xxhdpi", application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LanguageTests {
  Context context;
  PrivateState state;

  @Before
  public void setup() throws Exception {
    MainActivity.openingOff = true;
    Security.removeProvider("BC");
    Security.insertProviderAt(new org.bouncycastle.jce.provider.BouncyCastleProvider(), 1);
    Security.removeProvider("AndroidKeyStore");
    Security.addProvider(new AndroidTests.MemoryProvider());
    AndroidTests.MemoryStore.keys.clear();
    AndroidTests.MemoryStore.certs.clear();
    context = RuntimeEnvironment.getApplication();
    RepairTests.wipe(context.getNoBackupFilesDir());
    AndroidTests.reset();
    Str.init(context);
    Str.reread();
    state = PrivateState.get(context);
  }

  @After
  public void clean() {
    Str.reread();
  }

  void language(String tag) {
    state.put(Str.KEY, tag);
    Str.reread();
  }

  /** Everything the engine can say has words in each language, and its own English is unchanged. */
  @Test
  public void engineWordsAreShownInEveryLanguage() {
    String[] said = {
      "Overwrite completed; directory entry deleted",
      "Failed; file may be partly overwritten",
      "Read-back did not match written bytes",
      "Storage refused this operation (13)",
      "\"a.txt\" and \"b.txt\" are links to one file. Remove one of them before erasing.",
      Patterns.resolve("custom:12").name,
      Patterns.resolve("sequence:FF,00,R").name,
      Patterns.resolve("sequence:FF,00,R").description,
      "Free-space best effort"
    };
    for (Patterns.Method m : Patterns.ALL) {
      assertEquals(m.name, Words.show(m.name));
      assertEquals(m.description, Words.show(m.description));
    }
    for (String s : said) assertEquals(s, Words.show(s));
    assertEquals(Storage.limitations(), Str.t(R.string.limitations));
    for (String tag : Str.LANGUAGES) {
      if (tag.equals("en")) continue;
      language(tag);
      for (String s : said) assertNotEquals(tag, s, Words.show(s));
      assertNotEquals(tag, Storage.limitations(), Str.t(R.string.limitations));
      for (Patterns.Method m : Patterns.ALL) assertNotEquals(tag, m.name, Words.show(m.name));
      assertTrue(tag, Words.show("Storage refused this operation (13)").contains("13"));
      assertEquals(tag, "Something else", Words.show("Something else"));
    }
  }

  /** A report made in one language opens in another, and its signature still holds. */
  @Test
  public void reportsReadInAnyLanguage() throws Exception {
    language("ru");
    JSONObject signed =
        state.sign(
            new JSONObject()
                .put("status", "Completed with issues")
                .put("method", "Custom random · 12 passes")
                .put("scope", "Selected local items")
                .put("appVersion", "1.0.5")
                .put("started", 1797000000000L)
                .put("entries", new JSONArray().put(new JSONObject().put("status", "Not processed"))));
    state.report(signed);
    JSONObject saved = state.report(state.reports().getJSONObject(0).getString("id"));
    assertEquals("Completed with issues", Reports.payload(saved).getString("status"));
    language("de");
    assertTrue(PrivateState.valid(saved));
    assertTrue(Reports.summary(saved), Reports.summary(saved).contains("Mit Problemen abgeschlossen"));
    assertTrue(Reports.summary(saved).contains("12 Durchgänge"));
    assertTrue(Reports.summary(saved).contains("Nicht verarbeitet"));
    language("en");
    assertTrue(Reports.summary(saved).contains("Status: Completed with issues"));
    assertTrue(Reports.summary(saved).contains("Item 1 · Not processed"));
  }

  /** Only the word on screen, or the English one, confirms a big erase. */
  @Test
  public void confirmingWordsStayStrict() {
    assertTrue(Words.typed(" ERASE ", R.string.erase_word, "ERASE"));
    for (String wrong : new String[] {"", "erase", "ERAS", "LÖSCHEN"})
      assertFalse(wrong, Words.typed(wrong, R.string.erase_word, "ERASE"));
    language("de");
    assertTrue(Words.typed("LÖSCHEN", R.string.erase_word, "ERASE"));
    assertTrue(Words.typed("ERASE", R.string.erase_word, "ERASE"));
    assertFalse(Words.typed("löschen", R.string.erase_word, "ERASE"));
    assertFalse(Words.typed("KONTAKTE LÖSCHEN", R.string.erase_word, "ERASE"));
    language("tr");
    assertTrue(Words.typed("SİL", R.string.erase_word, "ERASE"));
    assertFalse(Words.typed("KİŞİLERİ SİL", R.string.erase_word, "ERASE"));
    for (String tag : Str.LANGUAGES) {
      language(tag);
      assertNotEquals(tag, Str.t(R.string.erase_word), Str.t(R.string.delete_contacts_word));
      assertEquals(tag, Str.t(R.string.erase_word), Str.t(R.string.erase_word).trim());
    }
  }
}
