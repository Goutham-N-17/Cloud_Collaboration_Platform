package com.collab.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.List;

/** Typed view of the {@code collab.*} settings in application.yml. */
@ConfigurationProperties("collab")
public record CollabProperties(Role role, URI publicUrl, Security security, Storage storage, Upload upload,
                               Quota quota, Retention retention, Jobs jobs, Scanner scanner, Calls calls) {

    public enum Role { API, WORKER, ALL }

    public enum JobMode { LOCAL, QUEUEFORGE }

    public enum ScannerMode { SIGNATURE, CLAMAV }

    public record Security(String signingSecret, String internalToken, Duration accessTokenTtl,
                           Duration refreshTokenTtl, Duration resetTokenTtl, Duration downloadTicketTtl,
                           boolean secureCookies, boolean trustedProxy, int registrationsPerHour) {
        public Security {
            requireSecret(signingSecret, "COLLAB_SIGNING_SECRET");
            requireSecret(internalToken, "COLLAB_INTERNAL_TOKEN");
        }

        private static void requireSecret(String value, String name) {
            if (value == null || value.length() < 32) {
                throw new IllegalArgumentException(name + " must be set to at least 32 characters");
            }
        }
    }

    public record Storage(URI endpoint, String region, String bucket, String accessKey, String secretKey) { }

    public record Upload(int partSize, long maxFileSize, Duration sessionTtl, Duration finalizeLease, int maxActiveSessions) { }

    public record Quota(long personalBytes, long teamBytes) { }

    public record Retention(Duration trash, int maxVersions) { }

    public record Jobs(JobMode mode, int maxAttempts, long pollIntervalMs, long maintenanceIntervalMs, QueueForge queueforge) { }

    public record QueueForge(URI url, String apiKey, String queue) { }

    public record Scanner(ScannerMode mode, String host, int port) { }

    public record Calls(Duration ringingTimeout, Duration connectingTimeout, Duration reconnectTimeout,
                        Duration presenceTtl, long sweepIntervalMs, String turnSecret,
                        List<String> stunUrls, List<String> turnUrls) { }

    public boolean runsWorker() {
        return role != Role.API;
    }

    public boolean runsApi() {
        return role != Role.WORKER;
    }
}
