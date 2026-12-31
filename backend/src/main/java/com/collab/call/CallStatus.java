package com.collab.call;

import java.util.Set;

/** The call state machine. A finished call never changes again. */
public enum CallStatus {
    INITIATED, RINGING, CONNECTING, CONNECTED, RECONNECTING, REJECTED, MISSED, CANCELLED, ENDED, FAILED;

    public Set<CallStatus> next() {
        return switch (this) {
            case INITIATED -> Set.of(RINGING, MISSED, FAILED);
            case RINGING -> Set.of(CONNECTING, REJECTED, MISSED, CANCELLED, FAILED);
            case CONNECTING -> Set.of(CONNECTED, FAILED, ENDED);
            case CONNECTED -> Set.of(RECONNECTING, ENDED, FAILED);
            case RECONNECTING -> Set.of(CONNECTED, ENDED, FAILED);
            default -> Set.of();
        };
    }

    public boolean isTerminal() {
        return next().isEmpty();
    }

    /** Peers may exchange connection data only in these states. */
    public boolean allowsSignaling() {
        return this == CONNECTING || this == CONNECTED || this == RECONNECTING;
    }
}
