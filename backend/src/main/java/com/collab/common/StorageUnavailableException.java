package com.collab.common;

/** Object storage did not answer or failed; the operation may be retried. */
public class StorageUnavailableException extends RuntimeException {
    public StorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
