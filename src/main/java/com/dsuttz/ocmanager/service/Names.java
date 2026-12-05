package com.dsuttz.ocmanager.service;

import java.text.Normalizer;
import java.util.Locale;

/** Shared name matching. The DSS module uses the same rules: lower case, accents stripped, spaces collapsed. */
public final class Names {
    private Names() {}

    public static String key(String name) {
        if (name == null) return "";
        String s = Normalizer.normalize(name, Normalizer.Form.NFKD).replaceAll("\\p{M}", "");
        return s.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }
}
