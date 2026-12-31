package com.collab.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;

/** Where file bytes live. Failures are reported as StorageUnavailableException. */
public interface ObjectStorage {
    record Part(int number, String id) { }

    void put(String key, Path file, String contentType);

    /** Streams {@code length} bytes starting at {@code offset}. The caller closes the stream. */
    InputStream open(String key, long offset, long length);

    OptionalLong size(String key);

    void delete(String key);

    String startMultipart(String key, String contentType);

    /** Returns the provider's identifier of the part. */
    String putPart(String key, String uploadId, int number, Path file);

    /** Safe to repeat: succeeds if an earlier call already completed the object. */
    void completeMultipart(String key, String uploadId, List<Part> parts, long expectedSize);

    void abortMultipart(String key, String uploadId);
}
