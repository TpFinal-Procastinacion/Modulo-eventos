package com.antiprocrastinacion.notificaciones.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.antiprocrastinacion.notificaciones.repository.FirestoreReadRepository;
import com.antiprocrastinacion.notificaciones.service.FcmNotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RankingChangedConsumerTest {

    @Mock private FirestoreReadRepository repository;
    @Mock private FcmNotificationService   fcmService;
    @Mock private Channel                  channel;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RankingChangedConsumer consumer;

    private static final long TAG = 1L;

    @BeforeEach
    void setUp() {
        consumer = new RankingChangedConsumer(repository, fcmService, objectMapper);
    }

    // ── identificación de destinatarios ──────────────────────────────────────

    @Test
    void handle_notifiesOnlyUsersWhoDropped_andAcks() throws Exception {
        // uid1: 1→2 (bajó), uid2: 2→1 (subió) → solo uid1 es destinatario
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "previousRanking":[{"userId":"uid1","rank":1},{"userId":"uid2","rank":2}],
                 "newRanking":[{"userId":"uid1","rank":2},{"userId":"uid2","rank":1}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
        when(repository.getFcmToken("uid1")).thenReturn(Optional.of("token-uid1"));
        when(fcmService.send(eq("token-uid1"), anyString(), anyString())).thenReturn(true);

        consumer.handle(payload, channel, TAG);

        verify(fcmService, times(1)).send(eq("token-uid1"), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void handle_skipsNewMembersAbsentFromPreviousRanking() throws Exception {
        // uid1 bajó, newUser solo está en newRanking → no se consulta Firestore para newUser
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "previousRanking":[{"userId":"uid1","rank":1}],
                 "newRanking":[{"userId":"uid1","rank":2},{"userId":"newUser","rank":1}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
        when(repository.getFcmToken("uid1")).thenReturn(Optional.of("token-uid1"));
        when(fcmService.send(eq("token-uid1"), anyString(), anyString())).thenReturn(true);

        consumer.handle(payload, channel, TAG);

        verify(repository, never()).getFcmToken("newUser");
        verify(channel).basicAck(TAG, false);
    }

    // ── previousRanking vacía ────────────────────────────────────────────────

    @Test
    void handle_acksWithoutNotifying_whenPreviousRankingIsEmpty() throws Exception {
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "previousRanking":[],
                 "newRanking":[{"userId":"uid1","rank":1}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;

        consumer.handle(payload, channel, TAG);

        verify(repository, never()).getFcmToken(anyString());
        verify(fcmService, never()).send(anyString(), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── problemas per-usuario: no frenan al resto ni impiden el ACK ─────────

    @Test
    void handle_acksWithoutSending_whenTokenIsAbsent() throws Exception {
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "previousRanking":[{"userId":"uid1","rank":1}],
                 "newRanking":[{"userId":"uid1","rank":2}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
        when(repository.getFcmToken("uid1")).thenReturn(Optional.empty());

        consumer.handle(payload, channel, TAG);

        verify(fcmService, never()).send(anyString(), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void handle_acksAndContinues_whenSendReturnsFalse() throws Exception {
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "previousRanking":[{"userId":"uid1","rank":1}],
                 "newRanking":[{"userId":"uid1","rank":2}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
        when(repository.getFcmToken("uid1")).thenReturn(Optional.of("bad-token"));
        when(fcmService.send(anyString(), anyString(), anyString())).thenReturn(false);

        consumer.handle(payload, channel, TAG);

        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── falla sistémica: NACK inmediato ──────────────────────────────────────

    @Test
    void handle_nacksWithoutRequeue_whenFirestoreThrows() throws Exception {
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "previousRanking":[{"userId":"uid1","rank":1}],
                 "newRanking":[{"userId":"uid1","rank":2}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
        when(repository.getFcmToken("uid1"))
                .thenThrow(new RuntimeException("Firestore connection refused"));

        consumer.handle(payload, channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    // ── payloads inválidos ───────────────────────────────────────────────────

    @Test
    void handle_nacksWithoutRequeue_whenPayloadIsMalformed() throws Exception {
        consumer.handle("{ esto no es json válido", channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test
    void handle_nacksWithoutRequeue_whenPreviousRankingIsNull() throws Exception {
        // previousRanking ausente del JSON → null tras deserializar
        String payload = """
                {"eventType":"ranking_changed","groupId":"grp1",
                 "newRanking":[{"userId":"uid1","rank":2}],
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;

        consumer.handle(payload, channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }
}
