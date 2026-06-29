package com.fileindexer.cli;

import java.util.HashMap;
import java.util.Map;

/**
 * Minimal {@code --flag value} / {@code --flag=value} / boolean {@code --flag}
 * argument parser. Deliberately dependency-free (no external CLI library) as the
 * project targets a small, fixed set of options.
 */
public final class ArgsParser {

    private final Map<String, String> values = new HashMap<>();

    private ArgsParser() {
    }

    /**
     * Parses an argv array. Tokens of the form {@code --key=value} and
     * {@code --key value} bind a value; a {@code --key} followed by another flag
     * (or end of input) is treated as a boolean and bound to {@code "true"}.
     */
    public static ArgsParser parse(String[] args) {
        ArgsParser parser = new ArgsParser();
        int i = 0;
        while (i < args.length) {
            String token = args[i];
            if (!token.startsWith("--")) {
                i++;
                continue;
            }
            String key = token.substring(2);
            int eq = key.indexOf('=');
            if (eq >= 0) {
                parser.values.put(key.substring(0, eq), key.substring(eq + 1));
                i++;
            } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                parser.values.put(key, args[i + 1]);
                i += 2;
            } else {
                parser.values.put(key, "true");
                i++;
            }
        }
        return parser;
    }

    public boolean has(String key) {
        return values.containsKey(key);
    }

    public String get(String key, String defaultValue) {
        return values.getOrDefault(key, defaultValue);
    }

    public String get(String key) {
        return values.get(key);
    }

    public int getInt(String key, int defaultValue) {
        String v = values.get(key);
        return v == null ? defaultValue : Integer.parseInt(v);
    }

    public boolean getBool(String key) {
        return "true".equalsIgnoreCase(values.get(key));
    }
}
