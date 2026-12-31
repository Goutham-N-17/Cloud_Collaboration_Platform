package com.collab.upload;

public enum UploadStatus {
    INITIATED, UPLOADING, FINALIZING, COMPLETED, CANCELLED, EXPIRED, FAILED;

    public boolean acceptsParts() {
        return this == INITIATED || this == UPLOADING;
    }

    public boolean isTerminal() {
        return !acceptsParts() && this != FINALIZING;
    }
}
