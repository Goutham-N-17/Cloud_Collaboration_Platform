package com.collab.call;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static com.collab.call.CallStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class CallStatusTest {
    @Test
    void finishedCallsNeverChange() {
        assertThat(Arrays.stream(values()).filter(CallStatus::isTerminal)).containsExactly(REJECTED, MISSED, CANCELLED, ENDED, FAILED);
    }

    @Test
    void onlyAnActiveCallAllowsSignaling() {
        assertThat(Arrays.stream(values()).filter(CallStatus::allowsSignaling)).containsExactly(CONNECTING, CONNECTED, RECONNECTING);
    }

    @Test
    void ringingCannotSkipTheAnswer() {
        assertThat(RINGING.next()).doesNotContain(CONNECTED, ENDED);
    }
}
