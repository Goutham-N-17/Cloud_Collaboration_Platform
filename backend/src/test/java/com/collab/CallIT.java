package com.collab;

import com.collab.support.IntegrationTest;
import com.collab.support.TestUser;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CallIT extends IntegrationTest {

    /** One browser tab. */
    private class Tab implements WebSocket.Listener {
        final List<JsonNode> received = new CopyOnWriteArrayList<>();
        final StringBuilder partial = new StringBuilder();
        final WebSocket socket;

        Tab(String ticket, String origin) {
            socket = HttpClient.newHttpClient().newWebSocketBuilder().header("Origin", origin).buildAsync(URI.create("ws://localhost:" + port + "/ws?ticket=" + ticket), this).join();
        }

        Tab(TestUser user) { this(ticket(user), "http://collab.test"); }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                try {
                    received.add(json.readTree(partial.toString()));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                partial.setLength(0);
            }
            ws.request(1);
            return null;
        }

        void send(String type, UUID call, Object payload) {
            try {
                socket.sendText(json.writeValueAsString(Map.of("v", 1, "type", type, "callId", call, "eventId", UUID.randomUUID(), "negotiation", 1, "payload", payload)), true).join();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        boolean got(String type, String fragment) {
            return received.stream().anyMatch(m -> m.path("type").asText().equals(type) && m.toString().contains(fragment));
        }
    }

    private static String ticket(TestUser user) { return user.post("/calls/socket-ticket", null).expect(200).text("ticket"); }

    private record Pair(TestUser one, TestUser two) { }

    private Pair colleagues() {
        TestUser one = register("caller");
        TestUser two = register("callee");
        two.join(one, one.team("Team").uuid("id"), "VIEWER");
        return new Pair(one, two);
    }

    private static TestUser.Answer dial(TestUser from, TestUser to) { return from.post("/calls", Map.of("receiverId", to.id)); }

    private String status(TestUser user, UUID call) { return user.get("/calls/" + call).text("status"); }

    @Test
    void aCompleteCall() {
        Pair p = colleagues();
        Tab caller = new Tab(p.one());
        Tab callee = new Tab(p.two());
        UUID call = dial(p.one(), p.two()).expect(201).uuid("id");
        eventually("ringing", () -> callee.got("CALL_INCOMING", call.toString()));
        caller.send("SDP_OFFER", call, Map.of("sdp", "too early"));
        eventually("refused before accept", () -> caller.got("ERROR", "INVALID_CALL_STATE"));
        p.one().post("/calls/" + call + "/accept", null).expect(403);
        p.two().post("/calls/" + call + "/accept", null).expect(200);
        p.two().post("/calls/" + call + "/accept", null).expect(409, "INVALID_CALL_STATE");
        caller.send("SDP_OFFER", call, Map.of("sdp", "offer-1"));
        eventually("offer arrives", () -> callee.got("SDP_OFFER", "offer-1"));
        callee.send("SDP_ANSWER", call, Map.of("sdp", "answer-1"));
        callee.send("ICE_CANDIDATE", call, Map.of("candidate", "ice-1"));
        eventually("answer arrives", () -> caller.got("SDP_ANSWER", "answer-1") && caller.got("ICE_CANDIDATE", "ice-1"));
        assertThat(callee.got("SDP_ANSWER", "answer-1")).isFalse();
        caller.send("CONNECTION_STATE", call, Map.of("connected", true));
        callee.send("CONNECTION_STATE", call, Map.of("connected", true));
        eventually("connected", () -> status(p.one(), call).equals("CONNECTED"));
        callee.send("CONNECTION_STATE", call, Map.of("connected", false));
        eventually("reconnecting", () -> status(p.one(), call).equals("RECONNECTING"));
        callee.send("CONNECTION_STATE", call, Map.of("connected", true));
        eventually("connected again", () -> status(p.one(), call).equals("CONNECTED"));
        assertThat(p.two().get("/calls/active").text("id")).isEqualTo(call.toString());
        assertThat(p.one().post("/calls/" + call + "/end", null).expect(200).body().get("durationSeconds").isNumber()).isTrue();
        p.two().post("/calls/" + call + "/end", null).expect(200);
        p.two().get("/calls/active").expect(204);
        assertThat(p.two().get("/calls/history").body()).hasSize(1);
        assertThat(jdbc.sql("SELECT string_agg(event_type, ',' ORDER BY id) FROM call_events WHERE call_id = ?").param(call).query(String.class).single())
                .isEqualTo("INITIATED,RINGING,CONNECTING,CONNECTED,RECONNECTING,CONNECTED,ENDED");
    }

    @Test
    void outsidersCannotListenOrSignal() {
        Pair p = colleagues();
        new Tab(p.one());
        Tab callee = new Tab(p.two());
        TestUser stranger = register("stranger");
        Tab spy = new Tab(stranger);
        UUID call = dial(p.one(), p.two()).expect(201).uuid("id");
        p.two().post("/calls/" + call + "/accept", null).expect(200);
        spy.send("SDP_OFFER", call, Map.of("sdp", "evil"));
        spy.send("CONNECTION_STATE", call, Map.of("connected", true));
        eventually("refused twice", () -> spy.received.stream().filter(m -> m.toString().contains("NOT_FOUND")).count() == 2);
        assertThat(callee.got("SDP_OFFER", "evil")).isFalse();
        assertThat(spy.got("CALL_STATE", call.toString())).isFalse();
        for (String action : List.of("accept", "reject", "cancel", "end")) {
            stranger.post("/calls/" + call + "/" + action, null).expect(404);
        }
        stranger.get("/calls/" + call).expect(404);
        dial(stranger, p.one()).expect(403);
        assertThat(stranger.get("/calls/presence/" + p.one().id).body().get("online").asBoolean()).isFalse();
        assertThat(p.two().get("/calls/presence/" + p.one().id).body().get("online").asBoolean()).isTrue();
    }

    @Test
    void theSocketNeedsAFreshTicketAndOurOrigin() {
        TestUser user = register("socket");
        String ticket = ticket(user);
        new Tab(ticket, "http://collab.test");
        assertThatThrownBy(() -> new Tab(ticket, "http://collab.test")).isInstanceOf(CompletionException.class);
        assertThatThrownBy(() -> new Tab("invented", "http://collab.test")).isInstanceOf(CompletionException.class);
        assertThatThrownBy(() -> new Tab(ticket(user), "http://evil.test")).isInstanceOf(CompletionException.class);
    }

    @Test
    void rejectCancelAndNoAnswer() {
        Pair p = colleagues();
        new Tab(p.two());
        UUID rejected = dial(p.one(), p.two()).expect(201).uuid("id");
        p.two().post("/calls/" + rejected + "/cancel", null).expect(403);
        assertThat(p.two().post("/calls/" + rejected + "/reject", null).expect(200).text("status")).isEqualTo("REJECTED");
        UUID cancelled = dial(p.one(), p.two()).expect(201).uuid("id");
        assertThat(p.one().post("/calls/" + cancelled + "/cancel", null).expect(200).text("status")).isEqualTo("CANCELLED");
        p.two().post("/calls/" + cancelled + "/accept", null).expect(409);
        UUID missed = dial(p.one(), p.two()).expect(201).uuid("id");
        eventually("missed", () -> status(p.one(), missed).equals("MISSED"));
        assertThat(p.two().get("/notifications").body().toString()).contains("MISSED_CALL");
        assertThat(p.one().get("/calls/" + missed).body().get("durationSeconds").isNull()).isTrue();
    }

    @Test
    void callingSomeoneOfflineIsAMissedCall() {
        Pair p = colleagues();
        TestUser.Answer call = dial(p.one(), p.two()).expect(201);
        assertThat(call.text("status")).isEqualTo("MISSED");
        assertThat(call.text("endReason")).isEqualTo("OFFLINE");
        p.one().get("/calls/active").expect(204);
    }

    @Test
    void busyUsersCannotBeCalled() {
        Pair p = colleagues();
        TestUser third = register("third");
        third.join(p.one(), UUID.fromString(p.one().get("/workspaces").body().get(1).get("id").asText()), "VIEWER");
        new Tab(p.one());
        new Tab(p.two());
        UUID call = dial(p.one(), p.two()).expect(201).uuid("id");
        dial(third, p.two()).expect(409, "USER_BUSY");
        dial(p.one(), p.two()).expect(409, "USER_BUSY");
        p.one().post("/calls/" + call + "/cancel", null).expect(200);
        dial(third, p.two()).expect(201);
    }

    @Test
    void twoPeopleCallingEachOtherGetOneCall() throws Exception {
        Pair p = colleagues();
        new Tab(p.one());
        new Tab(p.two());
        for (int round = 0; round < 5; round++) {
            Callable<TestUser.Answer> first = () -> dial(p.one(), p.two());
            Callable<TestUser.Answer> second = () -> dial(p.two(), p.one());
            List<Integer> results = new ArrayList<>();
            try (var pool = Executors.newFixedThreadPool(2)) {
                for (var result : pool.invokeAll(List.of(first, second))) {
                    TestUser.Answer answer = result.get();
                    results.add(answer.status());
                    if (answer.status() == 201) {
                        String caller = answer.body().get("caller").get("id").asText();
                        (caller.equals(p.one().id.toString()) ? p.one() : p.two()).post("/calls/" + answer.uuid("id") + "/cancel", null);
                    }
                }
            }
            assertThat(results).contains(201).allMatch(s -> s == 201 || s == 409);
        }
    }

    @Test
    void aCallEndsWhenABrowserDisappears() {
        Pair p = colleagues();
        Tab caller = new Tab(p.one());
        Tab callee = new Tab(p.two());
        UUID call = dial(p.one(), p.two()).expect(201).uuid("id");
        p.two().post("/calls/" + call + "/accept", null).expect(200);
        caller.send("CONNECTION_STATE", call, Map.of("connected", true));
        eventually("connected", () -> status(p.one(), call).equals("CONNECTED"));
        callee.socket.abort();
        eventually("failed", () -> status(p.one(), call).equals("FAILED"));
        p.one().get("/calls/active").expect(204);
    }

    @Test
    void relayCredentialsExpire() {
        JsonNode servers = register("ice").get("/calls/ice-servers").expect(200).body();
        assertThat(servers).hasSize(2);
        long expiry = Long.parseLong(servers.get(1).get("username").asText().split(":")[0]);
        assertThat(expiry).isBetween(System.currentTimeMillis() / 1000 + 3600, System.currentTimeMillis() / 1000 + 7300);
        assertThat(servers.get(1).get("credential").asText()).isNotBlank().doesNotContain("turn-secret");
    }
}
