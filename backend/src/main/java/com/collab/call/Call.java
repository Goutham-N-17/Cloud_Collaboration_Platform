package com.collab.call;

import java.time.Instant;
import java.util.UUID;

/** A row of calls. */
public record Call(UUID id, UUID callerId, UUID receiverId, CallStatus status, Instant startedAt, Instant answeredAt, Instant connectedAt,
                   Instant endedAt, String endReason, Instant stateChangedAt) {
    public boolean involves(UUID user) {
        return callerId.equals(user) || receiverId.equals(user);
    }

    public UUID peerOf(UUID user) {
        return callerId.equals(user) ? receiverId : callerId;
    }
}
