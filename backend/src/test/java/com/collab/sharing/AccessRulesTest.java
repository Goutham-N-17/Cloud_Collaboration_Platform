package com.collab.sharing;

import com.collab.workspace.WorkspaceRole;
import org.junit.jupiter.api.Test;

import static com.collab.sharing.PermissionLevel.*;
import static org.assertj.core.api.Assertions.assertThat;

class AccessRulesTest {
    @Test
    void theHighestSourceWins() {
        assertThat(AccessService.effective(null, NONE, false)).isEqualTo(NONE);
        assertThat(AccessService.effective(null, EDITOR, false)).isEqualTo(EDITOR);
        assertThat(AccessService.effective(WorkspaceRole.VIEWER, EDITOR, false)).isEqualTo(EDITOR);
        assertThat(AccessService.effective(WorkspaceRole.EDITOR, VIEWER, false)).isEqualTo(EDITOR);
        assertThat(AccessService.effective(WorkspaceRole.ADMIN, NONE, false)).isEqualTo(OWNER);
    }

    @Test
    void creatorsOwnTheirItemsOnlyAsEditingMembers() {
        assertThat(AccessService.effective(WorkspaceRole.EDITOR, NONE, true)).isEqualTo(OWNER);
        assertThat(AccessService.effective(WorkspaceRole.VIEWER, NONE, true)).isEqualTo(VIEWER);
        assertThat(AccessService.effective(null, NONE, true)).isEqualTo(NONE);
        assertThat(AccessService.effective(null, EDITOR, true)).isEqualTo(EDITOR);
    }
}
