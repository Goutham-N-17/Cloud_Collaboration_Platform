package com.collab.sharing;

/** Access to one file or folder. Each level includes all lower ones; the order matters. */
public enum PermissionLevel {
    NONE, VIEWER, COMMENTER, EDITOR, OWNER;

    public boolean allows(PermissionLevel needed) {
        return compareTo(needed) >= 0;
    }

    public PermissionLevel max(PermissionLevel other) {
        return compareTo(other) >= 0 ? this : other;
    }
}
