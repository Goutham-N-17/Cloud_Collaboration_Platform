package com.collab.workspace;

import com.collab.sharing.PermissionLevel;

/** Ordered from most to least powerful. */
public enum WorkspaceRole {
    OWNER(PermissionLevel.OWNER), ADMIN(PermissionLevel.OWNER), EDITOR(PermissionLevel.EDITOR),
    COMMENTER(PermissionLevel.COMMENTER), VIEWER(PermissionLevel.VIEWER);

    private final PermissionLevel files;

    WorkspaceRole(PermissionLevel files) {
        this.files = files;
    }

    /** The access this role gives to every file of the workspace. */
    public PermissionLevel files() {
        return files;
    }

    public boolean managesMembers() {
        return this == OWNER || this == ADMIN;
    }
}
