package com.mtn.eventos.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RankingChangedEventTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesExactlyTheContractFields() throws Exception {
        RankingChangedEvent event = new RankingChangedEvent(
                "g1",
                List.of(new RankingEntry("u1", 3)),
                List.of(new RankingEntry("u1", 1)),
                "2026-01-01T00:00:00Z");

        Map<String, Object> json = objectMapper.readValue(objectMapper.writeValueAsString(event), Map.class);

        assertThat(json.keySet()).containsExactlyInAnyOrder(
                "eventType", "groupId", "previousRanking", "newRanking", "timestamp");
    }

    @Test
    void rankingEntrySerializesExactlyUserIdAndRank() throws Exception {
        RankingEntry entry = new RankingEntry("u1", 3);

        Map<String, Object> json = objectMapper.readValue(objectMapper.writeValueAsString(entry), Map.class);

        assertThat(json.keySet()).containsExactlyInAnyOrder("userId", "rank");
        assertThat(json.get("userId")).isEqualTo("u1");
        assertThat(json.get("rank")).isEqualTo(3);
    }

    @Test
    void eventTypeIsAlwaysTheFixedLiteral() {
        RankingChangedEvent event = new RankingChangedEvent(
                "g1", List.of(), List.of(), "2026-01-01T00:00:00Z");

        assertThat(event.getEventType()).isEqualTo("ranking_changed");
    }
}
