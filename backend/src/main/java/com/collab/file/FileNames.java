package com.collab.file;

import com.collab.common.ApiException;

import java.text.Normalizer;

public final class FileNames {
    private FileNames() { }

    /** Names are only labels, never paths: object keys are generated, and separators are refused here. */
    public static String clean(String raw) {
        String name = Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC).strip();
        boolean unsafe = name.isEmpty() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.chars().anyMatch(c -> c == '/' || c == '\\' || Character.isISOControl(c) || isBidiControl(c));
        if (unsafe) {
            throw ApiException.badRequest("INVALID_NAME", "Names need 1 to 255 characters without slashes or control characters");
        }
        return name;
    }

    /** These can make "exe.pdf" out of "fdp.exe" on screen. */
    private static boolean isBidiControl(int c) {
        return c >= 0x202A && c <= 0x202E || c >= 0x2066 && c <= 0x2069;
    }

    /** report.pdf, 2 -> report (2).pdf */
    public static String numbered(String name, int number) {
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        String suffix = " (" + number + ")";
        int room = 255 - suffix.length() - extension.length();
        if (room < 1) {
            extension = "";
            room = 255 - suffix.length();
        }
        return stem.substring(0, Math.min(stem.length(), room)) + suffix + extension;
    }
}
