package com.collab.worker;

import com.collab.jobs.JobRef;
import com.collab.jobs.JobService;
import com.collab.jobs.JobType;
import com.collab.storage.ObjectStorage;
import com.collab.versioning.VersionService;
import com.collab.versioning.VersionService.Content;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/** Thumbnails, previews and searchable text. Their keys depend only on the object, so a repeat overwrites. */
public final class DerivativeHandlers {
    private DerivativeHandlers() { }

    public static String key(UUID object, String name) {
        return "derived/" + object + "/" + name;
    }

    abstract static class Base implements TaskHandler {
        final VersionService versions;
        final ObjectStorage storage;
        final Renderer renderer;
        final JdbcClient jdbc;

        Base(VersionService versions, ObjectStorage storage, Renderer renderer, JdbcClient jdbc) {
            this.versions = versions;
            this.storage = storage;
            this.renderer = renderer;
            this.jdbc = jdbc;
        }

        Optional<Content> source(JobRef job) {
            return versions.content(job.versionId()).filter(c -> "AVAILABLE".equals(c.status()));
        }

        void store(String key, byte[] bytes, String type) throws IOException {
            store(key, type, file -> Files.write(file, bytes));
        }

        void storePng(String key, BufferedImage image) throws IOException {
            store(key, "image/png", file -> ImageIO.write(image, "png", file.toFile()));
        }

        private interface Writer {
            void write(Path file) throws IOException;
        }

        private void store(String key, String type, Writer writer) throws IOException {
            Path file = Files.createTempFile("collab-derived-", ".tmp");
            try {
                writer.write(file);
                storage.put(key, file, type);
            } finally {
                Files.deleteIfExists(file);
            }
        }

        void setPreview(UUID version, String kind, String status, String key, String contentType, String code, String message) {
            jdbc.sql("UPDATE file_previews SET status = ?, object_key = ?, content_type = ?, error_code = ?, error_message = ?, updated_at = now() WHERE version_id = ? AND preview_type = ?")
                    .params(status, key, contentType, code, message, version, kind).update();
        }

        Runnable unsupported(JobRef job, String kind) {
            return () -> setPreview(job.versionId(), kind, "UNSUPPORTED", null, null, "UNSUPPORTED_TYPE", "There is no preview for this type of file");
        }
    }

    @Component
    static class Thumbnail extends Base {
        Thumbnail(VersionService versions, ObjectStorage storage, Renderer renderer, JdbcClient jdbc) {
            super(versions, storage, renderer, jdbc);
        }

        @Override
        public JobType type() { return JobType.FILE_THUMBNAIL_GENERATION; }

        @Override
        public Runnable run(JobRef job) throws IOException {
            Optional<Content> content = source(job);
            if (content.isEmpty()) {
                return NOTHING;
            }
            Optional<BufferedImage> picture = renderer.picture(content.get(), 256);
            if (picture.isEmpty()) {
                return unsupported(job, "THUMBNAIL");
            }
            String key = key(content.get().objectId(), "thumbnail.png");
            storePng(key, picture.get());
            return () -> setPreview(job.versionId(), "THUMBNAIL", "READY", key, "image/png", null, null);
        }

        @Override
        public void failed(JobRef job, String code, String message) {
            setPreview(job.versionId(), "THUMBNAIL", "FAILED", null, null, code, message);
        }
    }

    @Component
    static class Preview extends Base {
        Preview(VersionService versions, ObjectStorage storage, Renderer renderer, JdbcClient jdbc) {
            super(versions, storage, renderer, jdbc);
        }

        @Override
        public JobType type() { return JobType.FILE_PREVIEW_GENERATION; }

        @Override
        public Runnable run(JobRef job) throws IOException {
            Optional<Content> found = source(job);
            if (found.isEmpty()) {
                return NOTHING;
            }
            Content content = found.get();
            Optional<BufferedImage> picture = renderer.picture(content, 1600);
            if (picture.isPresent()) {
                String key = key(content.objectId(), "preview.png");
                storePng(key, picture.get());
                return () -> setPreview(job.versionId(), "PREVIEW", "READY", key, "image/png", null, null);
            }
            if (content.contentType().startsWith("text/") || content.contentType().equals("application/json")) {
                String key = key(content.objectId(), "preview.txt");
                store(key, renderer.plainText(content, 256 * 1024).getBytes(StandardCharsets.UTF_8), "text/plain");
                return () -> setPreview(job.versionId(), "PREVIEW", "READY", key, "text/plain", null, null);
            }
            return unsupported(job, "PREVIEW");
        }

        /** The original stays available; only its preview is marked as failed. */
        @Override
        public void failed(JobRef job, String code, String message) {
            setPreview(job.versionId(), "PREVIEW", "FAILED", null, null, code, message);
        }
    }

    @Component
    static class TextExtraction extends Base {
        private final JobService jobs;

        TextExtraction(VersionService versions, ObjectStorage storage, Renderer renderer, JdbcClient jdbc, JobService jobs) {
            super(versions, storage, renderer, jdbc);
            this.jobs = jobs;
        }

        @Override
        public JobType type() { return JobType.FILE_TEXT_EXTRACTION; }

        @Override
        public Runnable run(JobRef job) throws IOException {
            Optional<Content> found = source(job);
            if (found.isEmpty()) {
                return NOTHING;
            }
            Content content = found.get();
            Optional<String> text = renderer.text(content);
            if (text.isEmpty()) {
                return NOTHING;
            }
            store(key(content.objectId(), "text.txt"), text.get().getBytes(StandardCharsets.UTF_8), "text/plain");
            return () -> jobs.enqueue(JobType.SEARCH_INDEX_UPDATE, "search_index_update:" + job.versionId(), content.fileId(), content.versionId(), content.workspaceId(), Map.of());
        }
    }

    @Component
    static class SearchIndex extends Base {
        SearchIndex(VersionService versions, ObjectStorage storage, Renderer renderer, JdbcClient jdbc) {
            super(versions, storage, renderer, jdbc);
        }

        @Override
        public JobType type() { return JobType.SEARCH_INDEX_UPDATE; }

        @Override
        public Runnable run(JobRef job) throws IOException {
            Optional<Content> found = source(job);
            if (found.isEmpty()) {
                return NOTHING;
            }
            Content content = found.get();
            String key = key(content.objectId(), "text.txt");
            OptionalLong size = storage.size(key);
            if (size.isEmpty()) {
                return NOTHING;
            }
            String text;
            try (InputStream in = storage.open(key, 0, size.getAsLong())) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            // Only the current version is searchable; the result of an older one is ignored.
            return () -> jdbc.sql("""
                    INSERT INTO file_search_index (file_id, version_id, content)
                    SELECT id, current_version_id, ? FROM file_entries WHERE id = ? AND current_version_id = ?
                    ON CONFLICT (file_id) DO UPDATE SET version_id = excluded.version_id, content = excluded.content""")
                    .params(text, content.fileId(), content.versionId()).update();
        }
    }
}
