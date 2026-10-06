package com.mtn.eventos.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StreakAtRiskEventTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesExactlyTheContractFields() throws Exception {
        StreakAtRiskEvent event = new StreakAtRiskEvent("u1", 5, "2026-01-01T00:00:00Z");

        Map<String, Object> json = objectMapper.readValue(objectMapper.writeValueAsString(event), Map.class);

        assertThat(json.keySet()).containsExactlyInAnyOrder("eventType", "userId", "streakDays", "timestamp");
    }

    @Test
    void eventTypeIsAlwaysTheFixedLiteral() {
        StreakAtRiskEvent event = new StreakAtRiskEvent("u1", 5, "2026-01-01T00:00:00Z");

        assertThat(event.getEventType()).isEqualTo("streak_at_risk");
    }
}
