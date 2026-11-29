package com.wrmndfzzy.atomize.locale;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class AppLocaleHelperTest {

    @Test
    public void primaryZhVariantsAlwaysResolveToSimplifiedChinese() {
        List<String> zhInputs = Arrays.asList(
                "zh", "zh-CN", "zh_CN", "zh-SG", "zh-Hans", "zh-Hans-CN",
                "zh-Hant", "zh-Hant-TW", "zh-TW", "zh-HK", "zh-MO", "ZH-tw"
        );
        for (String tag : zhInputs) {
            assertEquals("Expected zh-CN for " + tag,
                    AppLocaleHelper.LANG_ZH_SIMPLIFIED,
                    AppLocaleHelper.resolveTargetTagFromTags(Collections.singletonList(tag)));
        }
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                AppLocaleHelper.resolveTargetLocale(Arrays.asList(Locale.TRADITIONAL_CHINESE, Locale.US)));
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                AppLocaleHelper.resolveTargetLocale(Arrays.asList(Locale.forLanguageTag("zh-HK"), Locale.ENGLISH)));
    }

    @Test
    public void primaryEnglishOrOtherLanguageIgnoresSecondaryChinese() {
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(Arrays.asList("en-US", "zh-CN")));
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(Arrays.asList("en-GB", "zh-Hans-CN")));
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(Arrays.asList("ja-JP", "zh-TW")));
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(Arrays.asList("ko-KR", "zh-CN")));
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(Arrays.asList("fr-FR", "zh-HK")));
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(Collections.emptyList()));
        assertEquals(AppLocaleHelper.LANG_EN,
                AppLocaleHelper.resolveTargetTagFromTags(null));

        assertEquals(Locale.ENGLISH,
                AppLocaleHelper.resolveTargetLocale(Arrays.asList(Locale.US, Locale.SIMPLIFIED_CHINESE)));
        assertEquals(Locale.ENGLISH,
                AppLocaleHelper.resolveTargetLocale(Arrays.asList(Locale.JAPAN, Locale.TRADITIONAL_CHINESE)));
    }

    @Test
    public void bilingualResourcesAreCompleteAndMatchPlaceholders() throws Exception {
        File resDir = new File("src/main/res");
        assertTrue("Expected res dir at " + resDir.getAbsolutePath(), resDir.isDirectory());

        Map<String, String> defaultEn = parseStringsXml(new File(resDir, "values/strings.xml"));
        Map<String, String> explicitEn = parseStringsXml(new File(resDir, "values-en/strings.xml"));
        Map<String, String> zh = parseStringsXml(new File(resDir, "values-zh/strings.xml"));
        Map<String, String> zhTw = parseStringsXml(new File(resDir, "values-zh-rTW/strings.xml"));
        Map<String, String> zhHk = parseStringsXml(new File(resDir, "values-zh-rHK/strings.xml"));

        assertEquals("Atomize", defaultEn.get("app_name"));
        assertEquals("Atomize", explicitEn.get("app_name"));
        assertEquals("原子化图像压缩器", zh.get("app_name"));
        assertEquals("原子化图像压缩器", zhTw.get("app_name"));
        assertEquals("原子化图像压缩器", zhHk.get("app_name"));

        assertEquals("values-en keys must match default values", defaultEn.keySet(), explicitEn.keySet());
        assertEquals("values-zh keys must match default values", defaultEn.keySet(), zh.keySet());
        assertEquals("values-zh-rTW must mirror simplified Chinese", zh, zhTw);
        assertEquals("values-zh-rHK must mirror simplified Chinese", zh, zhHk);

        Pattern placeholder = Pattern.compile("%(\\d+\\$)?[\\d.]*[sdf]");
        for (String key : defaultEn.keySet()) {
            String enVal = defaultEn.get(key);
            String zhVal = zh.get(key);
            assertNotNull(enVal);
            assertNotNull(zhVal);
            assertFalse("Empty EN string: " + key, enVal.trim().isEmpty());
            assertFalse("Empty ZH string: " + key, zhVal.trim().isEmpty());

            Set<String> enPh = extractPlaceholders(placeholder, enVal);
            Set<String> zhPh = extractPlaceholders(placeholder, zhVal);
            assertEquals("Format placeholders mismatch for key: " + key, enPh, zhPh);
        }
    }

    private static Set<String> extractPlaceholders(Pattern p, String text) {
        Set<String> out = new HashSet<>();
        Matcher m = p.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    private static Map<String, String> parseStringsXml(File file) throws Exception {
        assertTrue("Missing strings resource: " + file.getAbsolutePath(), file.isFile());
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
        NodeList nodes = doc.getElementsByTagName("string");
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            map.put(el.getAttribute("name"), el.getTextContent());
        }
        return map;
    }
}
