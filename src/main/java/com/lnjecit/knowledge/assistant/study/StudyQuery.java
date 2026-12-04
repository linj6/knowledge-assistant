package com.lnjecit.knowledge.assistant.study;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class StudyQuery {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private StudyQuery() {}

    public static String key(String query) {
        return WHITESPACE
                .matcher(Normalizer.normalize(query, Normalizer.Form.NFKC))
                .replaceAll(" ")
                .strip()
                .toLowerCase(Locale.ROOT);
    }
}
