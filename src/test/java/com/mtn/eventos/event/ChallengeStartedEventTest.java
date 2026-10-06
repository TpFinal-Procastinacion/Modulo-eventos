package com.mtn.eventos.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ChallengeStartedEventTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesExactlyTheContractFields() throws Exception {
        ChallengeStartedEvent event = new ChallengeStartedEvent("g1", "c1", "2026-01-01T00:00:00Z");

        Map<String, Object> json = objectMapper.readValue(objectMapper.writeValueAsString(event), Map.class);

        assertThat(json.keySet()).containsExactlyInAnyOrder("eventType", "groupId", "challengeId", "timestamp");
    }

    @Test
    void eventTypeIsAlwaysTheFixedLiteral() {
        ChallengeStartedEvent event = new ChallengeStartedEvent("g1", "c1", "2026-01-01T00:00:00Z");

        assertThat(event.getEventType()).isEqualTo("challenge_started");
    }
}
