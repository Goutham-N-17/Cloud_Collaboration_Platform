package com.collab.jobs;

/** Background work. {@code timeoutSeconds} limits one attempt. */
public enum JobType {
    FILE_INTEGRITY_CHECK("HIGH", 600), FILE_VIRUS_SCAN("HIGH", 600), FILE_THUMBNAIL_GENERATION("NORMAL", 120), FILE_PREVIEW_GENERATION("NORMAL", 120),
    FILE_TEXT_EXTRACTION("NORMAL", 180), SEARCH_INDEX_UPDATE("NORMAL", 60), FILE_CLEANUP("LOW", 60), EXPIRED_UPLOAD_CLEANUP("LOW", 300),
    RECYCLE_BIN_CLEANUP("LOW", 300), VERSION_CLEANUP("LOW", 120), EMAIL_NOTIFICATION("NORMAL", 60), STORAGE_USAGE_RECONCILIATION("LOW", 300);

    private final String priority;
    private final int timeoutSeconds;

    JobType(String priority, int timeoutSeconds) {
        this.priority = priority;
        this.timeoutSeconds = timeoutSeconds;
    }

    public String priority() { return priority; }

    public int timeoutSeconds() { return timeoutSeconds; }
}
