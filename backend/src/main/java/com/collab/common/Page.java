package com.collab.common;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;

/** One page of a list. Pass {@code nextCursor} back to read the next one; null means the end. */
public record Page<T>(List<T> items, String nextCursor) {
    public static final int MAX = 200;

    public static int limit(Integer requested) {
        return requested == null ? 50 : Math.clamp(requested, 1, MAX);
    }

    /** {@code rows} was read with limit + 1, so an extra row proves that another page exists. */
    public static <T> Page<T> of(List<T> rows, int limit, Function<T, String> position) {
        if (rows.size() <= limit) {
            return new Page<>(rows, null);
        }
        List<T> items = List.copyOf(rows.subList(0, limit));
        return new Page<>(items, encode(position.apply(items.getLast())));
    }

    public static String encode(String position) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(position.getBytes(StandardCharsets.UTF_8));
    }

    /** Splits a cursor into its fields; an empty array for the first page. */
    public static String[] decode(String cursor, int fields) {
        if (cursor == null || cursor.isBlank()) {
            return new String[0];
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\n", -1);
            if (parts.length == fields) {
                return parts;
            }
        } catch (IllegalArgumentException ignored) {
            // Reported below.
        }
        throw ApiException.badRequest("INVALID_CURSOR", "The page cursor is not valid");
    }
}
