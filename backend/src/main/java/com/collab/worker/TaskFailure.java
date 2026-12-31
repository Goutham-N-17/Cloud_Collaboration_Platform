package com.collab.worker;

/** A task that did not succeed. The message is shown to users. Permanent failures are not retried. */
public class TaskFailure extends RuntimeException {
    private final String code;
    private final boolean permanent;

    private TaskFailure(String code, String message, boolean permanent, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.permanent = permanent;
    }

    public static TaskFailure permanent(String code, String message) {
        return new TaskFailure(code, message, true, null);
    }

    public static TaskFailure temporary(String code, String message, Throwable cause) {
        return new TaskFailure(code, message, false, cause);
    }

    public String code() { return code; }

    public boolean permanent() { return permanent; }
}
