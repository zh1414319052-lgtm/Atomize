package com.wrmndfzzy.atomize.locale;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Resolves and applies the application language strictly from the first entry
 * of the system preferred language list:
 * - Primary language subtag == "zh" (including zh-CN, zh-SG, zh-Hans, zh-Hant, zh-TW, zh-HK, etc.)
 *   -> Simplified Chinese (zh-CN)
 * - Primary language subtag == "en" -> English (en)
 * - Any other primary language or unavailable locale -> English (en)
 *
 * Secondary preferred languages are intentionally ignored so [en-US, zh-CN] and
 * [ja-JP, zh-TW] consistently render in English.
 */
public final class AppLocaleHelper {

    public static final String LANG_ZH_SIMPLIFIED = "zh-CN";
    public static final String LANG_EN = "en";

    private AppLocaleHelper() {
    }

    /**
     * Pure helper for resolving target language tag from ordered BCP-47 tags or locale strings.
     */
    public static String resolveTargetTagFromTags(List<String> preferredTags) {
        if (preferredTags == null || preferredTags.isEmpty()) {
            return LANG_EN;
        }
        String first = preferredTags.get(0);
        if (first == null) {
            return LANG_EN;
        }
        String normalized = first.trim().replace('_', '-').toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return LANG_EN;
        }
        int sep = normalized.indexOf('-');
        String languageSubtag = sep >= 0 ? normalized.substring(0, sep) : normalized;
        if ("zh".equals(languageSubtag)) {
            return LANG_ZH_SIMPLIFIED;
        }
        return LANG_EN;
    }

    /**
     * Pure helper for resolving target Locale from an ordered list of Locales.
     */
    public static Locale resolveTargetLocale(List<Locale> preferredLocales) {
        if (preferredLocales == null || preferredLocales.isEmpty()) {
            return Locale.ENGLISH;
        }
        List<String> tags = new ArrayList<>(1);
        Locale primary = preferredLocales.get(0);
        if (primary != null) {
            String lang = primary.getLanguage();
            if (lang != null && !lang.trim().isEmpty()) {
                tags.add(lang);
            } else {
                tags.add(primary.toLanguageTag());
            }
        }
        String resolved = resolveTargetTagFromTags(tags);
        return LANG_ZH_SIMPLIFIED.equals(resolved) ? Locale.SIMPLIFIED_CHINESE : Locale.ENGLISH;
    }

    /**
     * Reads the un-overridden system primary language list from Resources.getSystem().
     */
    public static List<Locale> getSystemPreferredLocales() {
        Configuration sysConfig = Resources.getSystem().getConfiguration();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            LocaleList list = sysConfig.getLocales();
            if (list.isEmpty()) {
                return Collections.emptyList();
            }
            List<Locale> result = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                result.add(list.get(i));
            }
            return result;
        } else {
            @SuppressWarnings("deprecation")
            Locale legacy = sysConfig.locale;
            if (legacy == null) {
                return Collections.emptyList();
            }
            return Collections.singletonList(legacy);
        }
    }

    public static Locale getSystemResolvedLocale() {
        return resolveTargetLocale(getSystemPreferredLocales());
    }

    public static String getSystemResolvedTag() {
        return isSimplifiedChinese(getSystemResolvedLocale()) ? LANG_ZH_SIMPLIFIED : LANG_EN;
    }

    public static boolean isSimplifiedChinese(Locale locale) {
        return locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
    }

    /**
     * Wraps a Context so its resources use ONLY the resolved primary locale
     * (single-element LocaleList on API 24+ so Android never falls back to a secondary locale).
     */
    public static Context wrapContext(Context base) {
        return wrapContextForLocale(base, getSystemResolvedLocale());
    }

    public static Context wrapContextForLocale(Context base, Locale targetLocale) {
        if (base == null) {
            return null;
        }
        Locale effective = targetLocale != null ? targetLocale : Locale.ENGLISH;
        Locale.setDefault(effective);

        Configuration config = new Configuration(base.getResources().getConfiguration());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(new LocaleList(effective));
            config.setLocale(effective);
        } else {
            config.setLocale(effective);
        }
        return base.createConfigurationContext(config);
    }

    /**
     * Ensures the given context's configuration reflects the current system primary language.
     * Returns true if the resolved target language differs from previousTag.
     */
    public static boolean hasResolvedLanguageChanged(String previousTag) {
        if (previousTag == null) {
            return false;
        }
        return !previousTag.equals(getSystemResolvedTag());
    }
}
