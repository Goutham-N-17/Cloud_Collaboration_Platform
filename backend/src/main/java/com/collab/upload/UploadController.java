package com.collab.upload;

import com.collab.security.CurrentUser;
import com.collab.upload.UploadService.PartView;
import com.collab.upload.UploadService.SessionView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/uploads")
public class UploadController {
    private final UploadService uploads;

    public UploadController(UploadService uploads) {
        this.uploads = uploads;
    }

    public record StartUpload(UUID parentId, UUID fileId, @NotBlank String fileName, @NotNull @PositiveOrZero Long sizeBytes) { }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SessionView start(@CurrentUser UUID user, @RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9._:-]{8,100}") String key,
                             @Valid @RequestBody StartUpload body) {
        return uploads.start(user, key, new UploadService.Start(body.parentId(), body.fileId(), body.fileName(), body.sizeBytes()));
    }

    @GetMapping
    public List<SessionView> open(@CurrentUser UUID user) {
        return uploads.open(user);
    }

    @GetMapping("/{id}")
    public SessionView get(@CurrentUser UUID user, @PathVariable UUID id) {
        return uploads.get(user, id);
    }

    @PutMapping("/{id}/parts/{number}")
    public PartView part(@CurrentUser UUID user, @PathVariable UUID id, @PathVariable int number,
                         @RequestHeader("X-Checksum-Sha256") String checksum, HttpServletRequest request) throws IOException {
        return uploads.putPart(user, id, number, checksum, request.getContentLengthLong(), request.getInputStream());
    }

    @PostMapping("/{id}/complete")
    public SessionView complete(@CurrentUser UUID user, @PathVariable UUID id) {
        return uploads.complete(user, id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@CurrentUser UUID user, @PathVariable UUID id) {
        uploads.cancel(user, id);
    }
}
