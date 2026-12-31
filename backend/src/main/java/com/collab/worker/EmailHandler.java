package com.collab.worker;

import com.collab.auth.AuthService;
import com.collab.common.CollabProperties;
import com.collab.jobs.JobRef;
import com.collab.jobs.JobType;
import com.collab.workspace.WorkspaceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

/** Sends plain-text mail. A crash right after sending can repeat a message, but never lose one. */
@Component
class EmailHandler implements TaskHandler {
    private final JavaMailSender mail;
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final AuthService auth;
    private final WorkspaceService workspaces;
    private final String site;

    EmailHandler(JavaMailSender mail, JdbcClient jdbc, ObjectMapper json, AuthService auth, WorkspaceService workspaces, CollabProperties properties) {
        this.mail = mail;
        this.jdbc = jdbc;
        this.json = json;
        this.auth = auth;
        this.workspaces = workspaces;
        this.site = properties.publicUrl().toString();
    }

    @Override
    public JobType type() { return JobType.EMAIL_NOTIFICATION; }

    private record Recipient(String email, boolean wanted) { }

    @Override
    public Runnable run(JobRef job) throws IOException {
        JsonNode p = json.readTree(job.parameters());
        switch (p.path("template").asText()) {
            case "PASSWORD_RESET" -> send(recipient(p).email(), "Reset your password",
                    "Someone asked to reset your password. If it was you, open this link within 30 minutes:\n\n" + site + "/reset-password#" + auth.resetToken(job.resourceId())
                            + "\n\nIf it was not you, ignore this message.");
            case "INVITATION" -> {
                WorkspaceService.InvitationView invitation = workspaces.invitation(job.resourceId());
                if ("PENDING".equals(invitation.status())) {
                    send(invitation.invitedEmail(), "Invitation to " + oneLine(invitation.workspaceName()),
                            oneLine(invitation.invitedBy()) + " invited you to the workspace \"" + oneLine(invitation.workspaceName()) + "\".\n\nSign in or register with this address to answer: " + site + "/workspaces");
                }
            }
            case "SHARED" -> {
                Recipient to = recipient(p);
                Optional<String> name = jdbc.sql("SELECT name FROM file_entries WHERE id = ? AND deleted_at IS NULL").param(job.resourceId()).query(String.class).optional();
                if (to.wanted() && name.isPresent()) {
                    send(to.email(), "Shared with you: " + name.get(), "\"" + name.get() + "\" was shared with you.\n\n" + site + "/shared");
                }
            }
            default -> throw TaskFailure.permanent("UNKNOWN_TEMPLATE", "The message has an unknown type");
        }
        return NOTHING;
    }

    private Recipient recipient(JsonNode p) {
        return jdbc.sql("SELECT u.email, p.email_notifications AS wanted FROM users u JOIN user_profiles p ON p.user_id = u.id WHERE u.id = ?")
                .param(UUID.fromString(p.path("userId").asText())).query(Recipient.class).single();
    }

    private static String oneLine(String text) {
        return text.replaceAll("\\p{Cntrl}", " ");
    }

    private void send(String to, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom("no-reply@collab.local");
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        try {
            mail.send(message);
        } catch (MailException e) {
            throw TaskFailure.temporary("MAIL_UNAVAILABLE", "The mail server did not accept the message", e);
        }
    }
}
