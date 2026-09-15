package com.mtn.eventos.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StreakBrokenEventTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesExactlyTheContractFields() throws Exception {
        StreakBrokenEvent event = new StreakBrokenEvent("u1", "g1", "2026-01-01T00:00:00Z");

        Map<String, Object> json = objectMapper.readValue(objectMapper.writeValueAsString(event), Map.class);

        assertThat(json.keySet()).containsExactlyInAnyOrder(
                "eventType", "userId", "groupId", "timestamp");
    }

    @Test
    void eventTypeIsAlwaysTheFixedLiteral() {
        StreakBrokenEvent event = new StreakBrokenEvent("u1", "g1", "2026-01-01T00:00:00Z");

        assertThat(event.getEventType()).isEqualTo("streak_broken");
    }
}
