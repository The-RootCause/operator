package com.platform.sync.definition;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Flags literal values under secret-sounding keys ({@code apiKey}, {@code token}, {@code password},
 * {@code Authorization}…) in a definition document. Git-tracked files must reference secrets as
 * {@code {{secrets.NAME}}} / {@code {{vars.NAME}}} (environment variables), never carry them.
 */
public final class SecretLint {

    private static final Pattern SECRET_KEY = Pattern.compile(
            "(?i).*(api[_-]?key|secret|token|password|passwd|authorization|bearer|private[_-]?key|credential).*");

    private SecretLint() {
    }

    public static List<String> scan(Map<String, Object> raw) {
        List<String> out = new ArrayList<>();
        walk("", raw, out);
        return out;
    }

    private static void walk(String path, Object value, List<String> out) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                String key = String.valueOf(k);
                String child = path.isEmpty() ? key : path + "." + key;
                if (v instanceof String s && SECRET_KEY.matcher(key).matches() && looksLiteral(s)) {
                    out.add(child + " looks like a literal secret; reference an environment secret ({{secrets.NAME}}) instead");
                } else {
                    walk(child, v, out);
                }
            });
        } else if (value instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                walk(path + "[" + i + "]", list.get(i), out);
            }
        }
    }

    private static boolean looksLiteral(String s) {
        String v = s.trim();
        if (v.length() < 8 || v.contains("{{")) {
            return false;
        }
        String lower = v.toLowerCase(Locale.ROOT);
        return !lower.equals("bearer") && !lower.startsWith("http") && !v.contains(" ");
    }
}
