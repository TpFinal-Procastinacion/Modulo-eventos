package com.mtn.eventos.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StreakMilestoneEventTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesExactlyTheContractFields() throws Exception {
        StreakMilestoneEvent event = new StreakMilestoneEvent("u1", 7, "2026-01-01T00:00:00Z");

        Map<String, Object> json = objectMapper.readValue(objectMapper.writeValueAsString(event), Map.class);

        assertThat(json.keySet()).containsExactlyInAnyOrder("eventType", "userId", "streakDays", "timestamp");
    }

    @Test
    void eventTypeIsAlwaysTheFixedLiteral() {
        StreakMilestoneEvent event = new StreakMilestoneEvent("u1", 7, "2026-01-01T00:00:00Z");

        assertThat(event.getEventType()).isEqualTo("streak_milestone");
    }
}
