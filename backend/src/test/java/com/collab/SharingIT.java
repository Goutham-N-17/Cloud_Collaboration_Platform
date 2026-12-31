package com.collab;

import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SharingIT extends IntegrationTest {

    private UUID grant(TestUser owner, UUID file, TestUser to, String level) {
        return owner.post("/files/" + file + "/permissions", Map.of("recipient", to.name, "level", level)).expect(201).uuid("id");
    }

    /** The role matrix of the plan, checked through the API for every role. */
    @Test
    void theRoleMatrixIsEnforced() {
        TestUser owner = register("owner");
        UUID file = owner.uploadReady(owner.driveRoot(), "m.txt", "matrix");
        record Row(String level, int view, int comment, int modify, int manage) { }
        for (Row row : List.of(new Row("VIEWER", 200, 403, 403, 403), new Row("COMMENTER", 200, 201, 403, 403), new Row("EDITOR", 200, 201, 201, 403), new Row(null, 404, 404, 404, 404))) {
            TestUser user = register("role");
            if (row.level() != null) {
                grant(owner, file, user, row.level());
            }
            user.get("/files/" + file).expect(row.view());
            user.get("/files/" + file + "/download").expect(row.view());
            user.post("/files/" + file + "/download-url", null).expect(row.view());
            user.get("/files/" + file + "/versions").expect(row.view());
            user.get("/files/" + file + "/preview").expect(row.view());
            user.get("/files/" + file + "/comments").expect(row.view());
            user.get("/files/" + file + "/activity").expect(row.view());
            user.post("/files/" + file + "/comments", Map.of("content", "hi")).expect(row.comment());
            user.startUpload(Map.of("fileId", file, "fileName", "m.txt", "sizeBytes", 1)).expect(row.modify());
            user.get("/files/" + file + "/permissions").expect(row.manage());
            user.post("/files/" + file + "/share-links", Map.of("expiresInDays", 1)).expect(row.manage());
            // Deleting takes the file out of its folder, which even an editor of the file alone may not do.
            user.delete("/files/" + file).expect(row.level() == null ? 404 : row.level().equals("EDITOR") ? 404 : 403);
        }
        assertThat(owner.download(file)).isEqualTo("matrix");
    }

    @Test
    void revokingAGrantEndsEveryWayIn() {
        TestUser owner = register("owner");
        TestUser friend = register("friend");
        UUID file = owner.uploadReady(owner.driveRoot(), "secretword.txt", "uniquecontent");
        UUID permission = grant(owner, file, friend, "EDITOR");
        eventually("text is searchable", () -> friend.get("/files/search?q=uniquecontent").body().get("items").size() == 1);
        assertThat(friend.get("/files/shared-with-me").body()).hasSize(1);
        friend.put("/files/" + file + "/favourite").expect(204);
        String url = friend.post("/files/" + file + "/download-url", null).expect(200).text("url");
        owner.delete("/files/" + file + "/permissions/" + permission).expect(204);
        friend.get("/files/" + file).expect(404);
        friend.get("/files/" + file + "/download").expect(404);
        friend.get("/files/" + file + "/preview").expect(404);
        friend.get("/files/" + file + "/thumbnail").expect(404);
        anonymous().send("GET", url, null, Map.of()).expect(404);
        for (String list : List.of("/files/shared-with-me", "/files/favourites", "/files/recent")) {
            assertThat(friend.get(list).body()).as(list).isEmpty();
        }
        assertThat(friend.get("/files/search?q=uniquecontent").body().get("items")).isEmpty();
        assertThat(friend.get("/files/search?q=secretword").body().get("items")).isEmpty();
    }

    @Test
    void folderGrantsAreInheritedAndFollowMoves() {
        TestUser owner = register("owner");
        TestUser friend = register("friend");
        UUID drive = owner.driveId();
        UUID shared = owner.folder(drive, owner.driveRoot(), "shared");
        UUID secret = owner.folder(drive, owner.driveRoot(), "private");
        UUID inner = owner.folder(drive, shared, "inner");
        UUID file = owner.uploadReady(inner, "deep.txt", "deep");
        grant(owner, shared, friend, "EDITOR");
        assertThat(friend.download(file)).isEqualTo("deep");
        // The path starts at the shared folder; nothing above it is revealed.
        assertThat(friend.get("/files/" + file).body().get("path").findValuesAsText("name")).containsExactly("shared", "inner", "deep.txt");
        friend.get("/files/" + owner.driveRoot()).expect(404);
        friend.get("/workspaces/" + drive + "/files").expect(404);
        assertThat(friend.get("/workspaces/" + drive + "/files?parentId=" + inner).body().get("items")).hasSize(1);
        // An editor of the shared folder can neither pull things in from outside nor push them out.
        friend.post("/files/" + secret + "/move", Map.of("targetFolderId", shared, "expectedVersion", 0)).expect(404);
        friend.post("/files/" + inner + "/move", Map.of("targetFolderId", secret, "expectedVersion", 0)).expect(404);
        friend.post("/files/" + shared + "/move", Map.of("targetFolderId", inner, "expectedVersion", 0)).expect(404);
        owner.post("/files/" + inner + "/move", Map.of("targetFolderId", secret, "expectedVersion", 0)).expect(200);
        friend.get("/files/" + file).expect(404);
    }

    @Test
    void grantsCanBeChangedButNotToOwner() {
        TestUser owner = register("owner");
        TestUser friend = register("friend");
        UUID folder = owner.folder(owner.driveId(), owner.driveRoot(), "f");
        UUID permission = grant(owner, folder, friend, "VIEWER");
        assertThat(grant(owner, folder, friend, "COMMENTER")).isEqualTo(permission);
        owner.patch("/files/" + folder + "/permissions/" + permission, Map.of("level", "EDITOR")).expect(204);
        friend.folder(owner.driveId(), folder, "by friend");
        owner.patch("/files/" + folder + "/permissions/" + permission, Map.of("level", "OWNER")).expect(400, "INVALID_LEVEL");
        owner.post("/files/" + owner.driveRoot() + "/permissions", Map.of("recipient", friend.name, "level", "VIEWER")).expect(409, "ROOT_FOLDER");
        owner.post("/files/" + folder + "/permissions", Map.of("recipient", owner.name, "level", "VIEWER")).expect(400, "INVALID_RECIPIENT");
        // What a guest creates belongs to the drive: the guest cannot share it further.
        UUID own = UUID.fromString(friend.get("/workspaces/" + owner.driveId() + "/files?parentId=" + folder).body().get("items").get(0).get("id").asText());
        friend.get("/files/" + own + "/permissions").expect(403);
    }

    @Test
    void teamRolesApplyToFiles() {
        TestUser owner = register("owner");
        TestUser editor = register("editor");
        TestUser viewer = register("viewer");
        var team = owner.team("Team");
        UUID root = team.uuid("rootFolderId");
        editor.join(owner, team.uuid("id"), "EDITOR");
        viewer.join(owner, team.uuid("id"), "VIEWER");
        UUID mine = editor.uploadReady(root, "mine.txt", "x");
        UUID other = owner.uploadReady(root, "other.txt", "y");
        assertThat(viewer.download(mine)).isEqualTo("x");
        viewer.startUpload(Map.of("parentId", root, "fileName", "z", "sizeBytes", 1)).expect(403);
        viewer.get("/workspaces/" + team.uuid("id") + "/trash").expect(403);
        editor.get("/files/" + mine + "/permissions").expect(200);
        editor.get("/files/" + other + "/permissions").expect(403);
        editor.delete("/files/" + other).expect(204);
        editor.delete("/trash/" + other).expect(403);
        editor.delete("/files/" + mine).expect(204);
        editor.delete("/trash/" + mine).expect(204);
        owner.delete("/trash/" + other).expect(204);
        owner.delete("/workspaces/" + team.uuid("id") + "/members/" + viewer.id).expect(204);
        viewer.get("/workspaces/" + team.uuid("id") + "/files").expect(404);
    }

    private TestUser.Answer open(String url, String password) {
        String token = url.substring(url.indexOf('#') + 1);
        return anonymous().post("/shared/access", password == null ? Map.of("token", token) : Map.of("token", token, "password", password));
    }

    @Test
    void publicLinksShowOnlyWhatIsBelowThem() {
        TestUser owner = register("owner");
        UUID folder = owner.folder(owner.driveId(), owner.driveRoot(), "public");
        UUID inside = owner.uploadReady(folder, "in.txt", "inside");
        UUID outside = owner.uploadReady(owner.driveRoot(), "out.txt", "outside");
        TestUser.Answer link = owner.post("/files/" + folder + "/share-links", Map.of("expiresInDays", 1)).expect(201);
        assertThat(jdbc.sql("SELECT token_hash FROM share_links WHERE id = ?").param(link.uuid("id")).query(String.class).single()).isNotEqualTo(link.text("url").split("#")[1]);
        String access = open(link.text("url"), null).expect(200).text("accessToken");
        TestUser guest = anonymous();
        assertThat(guest.call("GET", "/shared/folders/" + folder, null, "X-Link-Access", access).expect(200).body()).hasSize(1);
        String url = guest.call("POST", "/shared/files/" + inside + "/download-url", null, "X-Link-Access", access).expect(200).text("url");
        assertThat(new String(guest.send("GET", url, null, Map.of()).expect(200).bytes())).isEqualTo("inside");
        guest.call("POST", "/shared/files/" + outside + "/download-url", null, "X-Link-Access", access).expect(404);
        guest.call("GET", "/shared/folders/" + owner.driveRoot(), null, "X-Link-Access", access).expect(404);
        // The link's token is no login.
        guest.token = access;
        guest.get("/files/" + inside).expect(401);
        guest.token = null;
        String issued = guest.call("POST", "/shared/files/" + inside + "/download-url", null, "X-Link-Access", access).expect(200).text("url");
        owner.delete("/share-links/" + link.uuid("id")).expect(204);
        guest.call("GET", "/shared/folders/" + folder, null, "X-Link-Access", access).expect(404);
        guest.send("GET", issued, null, Map.of()).expect(404);
        open(link.text("url"), null).expect(404);
    }

    @Test
    void linkPasswordsAndExpiry() {
        TestUser owner = register("owner");
        UUID file = owner.uploadReady(owner.driveRoot(), "p.txt", "p");
        TestUser.Answer link = owner.post("/files/" + file + "/share-links", Map.of("expiresInDays", 1, "password", "open sesame")).expect(201);
        open(link.text("url"), null).expect(401, "PASSWORD_REQUIRED");
        open(link.text("url"), "wrong").expect(401, "WRONG_PASSWORD");
        open(link.text("url"), "open sesame").expect(200);
        for (int i = 0; i < 8; i++) {
            open(link.text("url"), "guess " + i).expect(401);
        }
        open(link.text("url"), "open sesame").expect(429);
        TestUser.Answer old = owner.post("/files/" + file + "/share-links", Map.of("expiresInDays", 1)).expect(201);
        jdbc.sql("UPDATE share_links SET expires_at = now() - interval '1 second' WHERE id = ?").param(old.uuid("id")).update();
        open(old.text("url"), null).expect(404);
        owner.post("/files/" + file + "/share-links", Map.of("expiresInDays", 400)).expect(400);
    }

    @Test
    void commentsHaveRepliesAndAuthors() {
        TestUser owner = register("owner");
        TestUser friend = register("friend");
        UUID file = owner.uploadReady(owner.driveRoot(), "c.txt", "c");
        UUID other = owner.uploadReady(owner.driveRoot(), "d.txt", "d");
        grant(owner, file, friend, "COMMENTER");
        String path = "/files/" + file + "/comments";
        UUID comment = friend.post(path, Map.of("content", "First")).expect(201).uuid("id");
        UUID reply = owner.post(path, Map.of("content", "Reply", "parentCommentId", comment)).expect(201).uuid("id");
        owner.post("/files/" + other + "/comments", Map.of("content", "x", "parentCommentId", comment)).expect(404);
        friend.patch(path + "/" + reply, Map.of("content", "changed")).expect(403);
        friend.delete(path + "/" + reply).expect(403);
        owner.patch(path + "/" + comment, Map.of("content", "changed")).expect(403);
        friend.patch(path + "/" + comment, Map.of("content", "Edited")).expect(204);
        owner.delete(path + "/" + comment).expect(204);
        var list = friend.get(path).body();
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("content").asText()).isEmpty();
        assertThat(list.get(1).get("parentCommentId").asText()).isEqualTo(comment.toString());
        assertThat(owner.get("/notifications").body().toString()).contains("COMMENT_ADDED");
    }
}
