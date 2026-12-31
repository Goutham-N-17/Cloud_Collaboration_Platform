package com.collab.file;

import com.collab.common.ApiException;
import com.collab.common.Page;
import com.collab.common.RateLimiter;
import com.collab.file.FileQueries.EntryView;
import com.collab.security.CurrentUser;
import com.collab.sharing.AccessService;
import com.collab.sharing.AccessService.Access;
import com.collab.sharing.PermissionLevel;
import com.collab.versioning.VersionService;
import com.collab.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class FileController {
    private final FileService files;
    private final FileQueries queries;
    private final AccessService access;
    private final VersionService versions;
    private final ActivityService activity;
    private final WorkspaceService workspaces;
    private final DownloadTickets tickets;
    private final ContentResponder responder;
    private final RateLimiter limiter;
    private final JdbcClient jdbc;

    public FileController(FileService files, FileQueries queries, AccessService access, VersionService versions, ActivityService activity,
                          WorkspaceService workspaces, DownloadTickets tickets, ContentResponder responder, RateLimiter limiter, JdbcClient jdbc) {
        this.files = files;
        this.queries = queries;
        this.access = access;
        this.versions = versions;
        this.activity = activity;
        this.workspaces = workspaces;
        this.tickets = tickets;
        this.responder = responder;
        this.limiter = limiter;
        this.jdbc = jdbc;
    }

    public record NewFolder(UUID parentId, @NotNull String name) { }

    public record Rename(@NotNull String name, @NotNull Long expectedVersion) { }

    public record Move(@NotNull UUID targetFolderId, @NotNull Long expectedVersion) { }

    public record Copy(@NotNull UUID targetFolderId) { }

    public record Details(EntryView item, PermissionLevel permission, List<FileQueries.Crumb> path) { }

    public record PreviewView(String status, String contentType, String errorCode, String errorMessage) { }

    private record PreviewRow(String status, String objectKey, String contentType, String errorCode, String errorMessage) { }

    // ---- lists

    /** Lists a folder; without parentId the top folder of the workspace. */
    @GetMapping("/workspaces/{id}/files")
    public Page<EntryView> list(@CurrentUser UUID user, @PathVariable UUID id, @RequestParam(required = false) UUID parentId,
                                @RequestParam(defaultValue = "NAME") FileQueries.Sort sort, @RequestParam(defaultValue = "false") boolean descending,
                                @RequestParam(required = false) String type, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        UUID folder = parentId;
        if (folder == null) {
            workspaces.requireMember(user, id);
            folder = files.root(id);
        }
        if (!files.requireFolder(user, folder, PermissionLevel.VIEWER).workspaceId().equals(id)) {
            throw ApiException.notFound("Folder");
        }
        return queries.children(user, folder, sort, descending, type, cursor, Page.limit(limit));
    }

    @GetMapping("/files/recent")
    public List<EntryView> recent(@CurrentUser UUID user) { return queries.recent(user); }

    @GetMapping("/files/favourites")
    public List<EntryView> favourites(@CurrentUser UUID user) { return queries.favourites(user); }

    @GetMapping("/files/shared-with-me")
    public List<EntryView> shared(@CurrentUser UUID user) { return queries.sharedWithMe(user); }

    @GetMapping("/files/search")
    public Page<EntryView> search(@CurrentUser UUID user, @RequestParam(name = "q", required = false) String text, @RequestParam(required = false) UUID workspaceId,
                                  @RequestParam(required = false) UUID folderId, @RequestParam(required = false) String type, @RequestParam(required = false) String owner,
                                  @RequestParam(required = false) Instant modifiedAfter, @RequestParam(required = false) Instant modifiedBefore,
                                  @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        limiter.check("search", user.toString(), 120, Duration.ofMinutes(1));
        String query = text == null || text.isBlank() ? null : text.strip();
        if (query != null && query.length() > 200) {
            throw ApiException.badRequest("QUERY_TOO_LONG", "Search for at most 200 characters");
        }
        return queries.search(user, new FileQueries.SearchFilter(query, workspaceId, folderId, type, owner, modifiedAfter, modifiedBefore), cursor, Page.limit(limit));
    }

    // ---- one item

    @PostMapping("/workspaces/{id}/folders")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryView createFolder(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody NewFolder body) {
        return files.createFolder(user, id, body.parentId(), body.name());
    }

    @GetMapping("/files/{id}")
    public Details get(@CurrentUser UUID user, @PathVariable UUID id) {
        Access found = access.require(user, id, PermissionLevel.VIEWER);
        return new Details(queries.view(user, id), found.level(), queries.path(user, id));
    }

    @PatchMapping("/files/{id}")
    public EntryView rename(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody Rename body) {
        return files.rename(user, id, body.name(), body.expectedVersion());
    }

    @DeleteMapping("/files/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void trash(@CurrentUser UUID user, @PathVariable UUID id) { files.trash(user, id); }

    @PostMapping("/files/{id}/move")
    public EntryView move(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody Move body) {
        return files.move(user, id, body.targetFolderId(), body.expectedVersion());
    }

    @PostMapping("/files/{id}/copy")
    @ResponseStatus(HttpStatus.CREATED)
    public EntryView copy(@CurrentUser UUID user, @PathVariable UUID id, @Valid @RequestBody Copy body) { return files.copy(user, id, body.targetFolderId()); }

    @PutMapping("/files/{id}/favourite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void favourite(@CurrentUser UUID user, @PathVariable UUID id) { files.favourite(user, id, true); }

    @DeleteMapping("/files/{id}/favourite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfavourite(@CurrentUser UUID user, @PathVariable UUID id) { files.favourite(user, id, false); }

    @GetMapping("/files/{id}/activity")
    public List<ActivityService.ActivityView> activity(@CurrentUser UUID user, @PathVariable UUID id) {
        access.require(user, id, PermissionLevel.VIEWER);
        return activity.ofFile(id);
    }

    @GetMapping("/workspaces/{id}/activity")
    public List<ActivityService.ActivityView> workspaceActivity(@CurrentUser UUID user, @PathVariable UUID id) {
        workspaces.requireMember(user, id);
        return activity.ofWorkspace(id);
    }

    // ---- content

    @GetMapping("/files/{id}/download")
    public void download(@CurrentUser UUID user, @PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        FileEntry file = access.require(user, id, PermissionLevel.VIEWER).entry();
        VersionService.Content content = versions.currentContent(file);
        activity.record(file, user, "DOWNLOADED");
        send(request, response, content, false);
    }

    /** A URL valid for one minute that the browser can open directly. */
    @PostMapping("/files/{id}/download-url")
    public DownloadTickets.Ticket downloadUrl(@CurrentUser UUID user, @PathVariable UUID id, @RequestParam(defaultValue = "false") boolean inline) {
        FileEntry file = access.require(user, id, PermissionLevel.VIEWER).entry();
        VersionService.Content content = versions.currentContent(file);
        if (!inline) {
            activity.record(file, user, "DOWNLOADED");
        }
        return tickets.forUser(user, content.versionId(), inline);
    }

    @GetMapping("/downloads/{ticket}")
    public void redeem(@PathVariable String ticket, HttpServletRequest request, HttpServletResponse response) throws IOException {
        DownloadTickets.Redeemed redeemed = tickets.redeem(ticket);
        send(request, response, redeemed.content(), redeemed.inline());
    }

    private void send(HttpServletRequest request, HttpServletResponse response, VersionService.Content content, boolean inline) throws IOException {
        responder.send(request, response, content.objectKey(), content.sizeBytes(), content.fileName(), content.contentType(), inline);
    }

    /** The state of the preview of the current version, with a reason if there is none. */
    @GetMapping("/files/{id}/preview")
    public PreviewView preview(@CurrentUser UUID user, @PathVariable UUID id) {
        PreviewRow row = findPreview(user, id, "PREVIEW");
        return new PreviewView(row.status(), row.contentType(), row.errorCode(), row.errorMessage());
    }

    @GetMapping("/files/{id}/preview/content")
    public void previewContent(@CurrentUser UUID user, @PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        sendDerived(findPreview(user, id, "PREVIEW"), request, response);
    }

    @GetMapping("/files/{id}/thumbnail")
    public void thumbnail(@CurrentUser UUID user, @PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        sendDerived(findPreview(user, id, "THUMBNAIL"), request, response);
    }

    private PreviewRow findPreview(UUID user, UUID id, String type) {
        VersionService.Content content = versions.currentContent(access.require(user, id, PermissionLevel.VIEWER).entry());
        return jdbc.sql("SELECT status, object_key, content_type, error_code, error_message FROM file_previews WHERE version_id = ? AND preview_type = ?")
                .params(content.versionId(), type).query(PreviewRow.class).optional().orElseThrow(() -> ApiException.notFound("Preview"));
    }

    private void sendDerived(PreviewRow row, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"READY".equals(row.status())) {
            throw ApiException.notFound("Preview");
        }
        responder.sendWhole(request, response, row.objectKey(), "preview", row.contentType());
    }

    // ---- versions

    @GetMapping("/files/{id}/versions")
    public List<VersionService.VersionView> versions(@CurrentUser UUID user, @PathVariable UUID id) { return versions.list(user, id); }

    @GetMapping("/files/{id}/versions/{versionId}/download")
    public void downloadVersion(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID versionId, HttpServletRequest request, HttpServletResponse response) throws IOException {
        FileEntry file = access.require(user, id, PermissionLevel.VIEWER).entry();
        VersionService.Content content = versions.versionContent(id, versionId);
        activity.record(file, user, "DOWNLOADED");
        send(request, response, content, false);
    }

    @PostMapping("/files/{id}/versions/{versionId}/download-url")
    public DownloadTickets.Ticket versionUrl(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID versionId) {
        FileEntry file = access.require(user, id, PermissionLevel.VIEWER).entry();
        versions.versionContent(id, versionId);
        activity.record(file, user, "DOWNLOADED");
        return tickets.forUser(user, versionId, false);
    }

    @PostMapping("/files/{id}/versions/{versionId}/restore")
    public Map<String, UUID> restoreVersion(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable UUID versionId) {
        return Map.of("versionId", versions.restore(user, id, versionId));
    }

    // ---- recycle bin

    @GetMapping("/workspaces/{id}/trash")
    public List<EntryView> trashed(@CurrentUser UUID user, @PathVariable UUID id) { return files.listTrash(user, id); }

    @PostMapping("/trash/{fileId}/restore")
    public EntryView restore(@CurrentUser UUID user, @PathVariable UUID fileId) { return files.restore(user, fileId); }

    @DeleteMapping("/trash/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void purge(@CurrentUser UUID user, @PathVariable UUID fileId) { files.purge(user, fileId); }
}
