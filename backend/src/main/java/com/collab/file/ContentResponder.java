package com.collab.file;

import com.collab.common.ApiException;
import com.collab.storage.ObjectStorage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/** Streams stored bytes to the browser without ever letting them run as a page of our site. */
@Component
public class ContentResponder {
    /** Only types a browser shows without running any code in them. SVG and HTML are not here on purpose. */
    private static final Set<String> INLINE = Set.of("image/png", "image/jpeg", "image/gif", "image/webp", "video/mp4", "video/webm",
            "audio/mpeg", "audio/ogg", "audio/wav", "text/plain");

    private final ObjectStorage storage;

    public ContentResponder(ObjectStorage storage) {
        this.storage = storage;
    }

    /** For derived objects, whose size only the storage knows. */
    public void sendWhole(HttpServletRequest request, HttpServletResponse response, String objectKey, String name, String contentType) throws IOException {
        long size = storage.size(objectKey).orElseThrow(() -> ApiException.notFound("Preview"));
        send(request, response, objectKey, size, name, contentType, true);
    }

    public void send(HttpServletRequest request, HttpServletResponse response, String objectKey, long size, String name, String contentType, boolean inline) throws IOException {
        long start = 0;
        long end = size - 1;
        boolean partial = false;
        String header = request.getHeader(HttpHeaders.RANGE);
        if (header != null && size > 0) {
            try {
                List<HttpRange> ranges = HttpRange.parseRanges(header);
                // Several ranges in one request are answered with the whole file, which HTTP allows.
                if (ranges.size() == 1) {
                    start = ranges.getFirst().getRangeStart(size);
                    end = ranges.getFirst().getRangeEnd(size);
                    if (start > end) {
                        throw new IllegalArgumentException("Range starts after the end");
                    }
                    partial = true;
                }
            } catch (IllegalArgumentException e) {
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + size);
                throw new ApiException(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, "INVALID_RANGE", "The requested range is not valid");
            }
        }
        long length = end - start + 1;
        // Everything that can fail comes before the headers of the file; an error answer must not inherit them.
        try (InputStream in = storage.open(objectKey, start, length)) {
            boolean show = inline && INLINE.contains(contentType);
            if (partial) {
                response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + size);
            }
            response.setHeader(HttpHeaders.CONTENT_TYPE, show ? contentType + (contentType.startsWith("text/") ? ";charset=UTF-8" : "") : "application/octet-stream");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, (show ? ContentDisposition.inline() : ContentDisposition.attachment()).filename(name, StandardCharsets.UTF_8).build().toString());
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'; media-src 'self'; img-src 'self'");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
            response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
            response.setContentLengthLong(length);
            in.transferTo(response.getOutputStream());
        }
    }
}
