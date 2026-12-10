package org.levimc.launcher.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class LanguageOptionTest {
    private static final String[] CODES = {"en", "zh-CN", "zh-TW", "de", "it", "pl"};

    @Test
    public void choosesChineseByScriptAndOthersByLanguage() {
        assertEquals(1, LanguageManager.optionIndex(CODES, "zh-CN"));
        assertEquals(1, LanguageManager.optionIndex(CODES, "zh"));
        assertEquals(1, LanguageManager.optionIndex(CODES, "zh-Hans-SG"));
        assertEquals(2, LanguageManager.optionIndex(CODES, "zh-TW"));
        assertEquals(2, LanguageManager.optionIndex(CODES, "zh-HK"));
        assertEquals(2, LanguageManager.optionIndex(CODES, "zh-Hant"));
        assertEquals(3, LanguageManager.optionIndex(CODES, "de-AT"));
        assertEquals(5, LanguageManager.optionIndex(CODES, "pl"));
        assertEquals(0, LanguageManager.optionIndex(CODES, "xx"));
    }
}
