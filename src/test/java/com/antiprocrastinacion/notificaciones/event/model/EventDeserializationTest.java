package com.antiprocrastinacion.notificaciones.event.model;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

class EventDeserializationTest {

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    // ── ranking_changed ──────────────────────────────────────────────────────

    @Test
    void rankingChangedEvent_allFieldsPopulated() throws Exception {
        String json = """
                {
                  "eventType": "ranking_changed",
                  "groupId": "grp1",
                  "previousRanking": [
                    {"userId": "uid1", "rank": 1},
                    {"userId": "uid2", "rank": 2}
                  ],
                  "newRanking": [
                    {"userId": "uid1", "rank": 2},
                    {"userId": "uid2", "rank": 1}
                  ],
                  "timestamp": "2024-01-15T10:30:00Z"
                }
                """;

        RankingChangedEvent event = mapper.readValue(json, RankingChangedEvent.class);

        assertThat(event.getEventType()).isEqualTo("ranking_changed");
        assertThat(event.getGroupId()).isEqualTo("grp1");
        assertThat(event.getTimestamp()).isEqualTo("2024-01-15T10:30:00Z");

        assertThat(event.getPreviousRanking()).hasSize(2);
        assertThat(event.getPreviousRanking().get(0).getUserId()).isEqualTo("uid1");
        assertThat(event.getPreviousRanking().get(0).getRank()).isEqualTo(1);
        assertThat(event.getPreviousRanking().get(1).getUserId()).isEqualTo("uid2");
        assertThat(event.getPreviousRanking().get(1).getRank()).isEqualTo(2);

        assertThat(event.getNewRanking()).hasSize(2);
        assertThat(event.getNewRanking().get(0).getUserId()).isEqualTo("uid1");
        assertThat(event.getNewRanking().get(0).getRank()).isEqualTo(2);
        assertThat(event.getNewRanking().get(1).getUserId()).isEqualTo("uid2");
        assertThat(event.getNewRanking().get(1).getRank()).isEqualTo(1);
    }

    @Test
    void rankingChangedEvent_emptyPreviousRanking_producesEmptyListNotNull() throws Exception {
        String json = """
                {
                  "eventType": "ranking_changed",
                  "groupId": "grp1",
                  "previousRanking": [],
                  "newRanking": [{"userId": "uid1", "rank": 1}],
                  "timestamp": "2024-01-15T10:30:00Z"
                }
                """;

        RankingChangedEvent event = mapper.readValue(json, RankingChangedEvent.class);

        assertThat(event.getPreviousRanking()).isNotNull().isEmpty();
    }

    @Test
    void rankingChangedEvent_unknownField_doesNotThrow() {
        String json = """
                {
                  "eventType": "ranking_changed",
                  "groupId": "grp1",
                  "previousRanking": [],
                  "newRanking": [],
                  "timestamp": "2024-01-15T10:30:00Z",
                  "extraField": "valor_desconocido"
                }
                """;

        assertThatNoException().isThrownBy(() ->
                mapper.readValue(json, RankingChangedEvent.class));
    }

    // ── challenge_ended ──────────────────────────────────────────────────────

    @Test
    void challengeEndedEvent_allFieldsPopulated() throws Exception {
        String json = """
                {
                  "eventType": "challenge_ended",
                  "groupId": "grp1",
                  "challengeId": "ch1",
                  "timestamp": "2024-01-15T10:30:00Z"
                }
                """;

        ChallengeEndedEvent event = mapper.readValue(json, ChallengeEndedEvent.class);

        assertThat(event.getEventType()).isEqualTo("challenge_ended");
        assertThat(event.getGroupId()).isEqualTo("grp1");
        assertThat(event.getChallengeId()).isEqualTo("ch1");
        assertThat(event.getTimestamp()).isEqualTo("2024-01-15T10:30:00Z");
    }

    @Test
    void challengeEndedEvent_unknownField_doesNotThrow() {
        String json = """
                {
                  "eventType": "challenge_ended",
                  "groupId": "grp1",
                  "challengeId": "ch1",
                  "timestamp": "2024-01-15T10:30:00Z",
                  "extraField": "valor_desconocido"
                }
                """;

        assertThatNoException().isThrownBy(() ->
                mapper.readValue(json, ChallengeEndedEvent.class));
    }

    // ── streak_broken ────────────────────────────────────────────────────────

    @Test
    void streakBrokenEvent_allFieldsPopulated() throws Exception {
        String json = """
                {
                  "eventType": "streak_broken",
                  "userId": "uid1",
                  "groupId": "grp1",
                  "timestamp": "2024-01-15T10:30:00Z"
                }
                """;

        StreakBrokenEvent event = mapper.readValue(json, StreakBrokenEvent.class);

        assertThat(event.getEventType()).isEqualTo("streak_broken");
        assertThat(event.getUserId()).isEqualTo("uid1");
        assertThat(event.getGroupId()).isEqualTo("grp1");
        assertThat(event.getTimestamp()).isEqualTo("2024-01-15T10:30:00Z");
    }

    @Test
    void streakBrokenEvent_unknownField_doesNotThrow() {
        String json = """
                {
                  "eventType": "streak_broken",
                  "userId": "uid1",
                  "groupId": "grp1",
                  "timestamp": "2024-01-15T10:30:00Z",
                  "extraField": "valor_desconocido"
                }
                """;

        assertThatNoException().isThrownBy(() ->
                mapper.readValue(json, StreakBrokenEvent.class));
    }

    // ── timestamp se preserva como String ───────────────────────────────────

    @Test
    void timestamp_preservedAsStringWithoutTransformation() throws Exception {
        String isoTimestamp = "2024-06-30T23:59:59.999Z";
        String json = String.format("""
                {
                  "eventType": "streak_broken",
                  "userId": "uid1",
                  "groupId": "grp1",
                  "timestamp": "%s"
                }
                """, isoTimestamp);

        StreakBrokenEvent event = mapper.readValue(json, StreakBrokenEvent.class);

        assertThat(event.getTimestamp()).isEqualTo(isoTimestamp);
    }
}
