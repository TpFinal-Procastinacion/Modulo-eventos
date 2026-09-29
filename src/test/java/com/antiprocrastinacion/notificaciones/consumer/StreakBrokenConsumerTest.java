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

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StreakBrokenConsumerTest {

    @Mock private FirestoreReadRepository repository;
    @Mock private FcmNotificationService   fcmService;
    @Mock private Channel                  channel;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StreakBrokenConsumer consumer;

    private static final long   TAG      = 1L;
    private static final String USER_ID  = "uid1";
    private static final String GROUP_ID = "grp1";
    private static final String TOKEN    = "fcm-token-uid1";

    @BeforeEach
    void setUp() {
        consumer = new StreakBrokenConsumer(repository, fcmService, objectMapper);
    }

    private String payload() {
        return """
                {"eventType":"streak_broken","userId":"uid1","groupId":"grp1",
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
    }

    // ── token ausente: ACK sin envío ─────────────────────────────────────────

    @Test
    void handle_acksWithoutSending_whenUserHasNoFcmToken() throws Exception {
        when(repository.getFcmToken(USER_ID)).thenReturn(Optional.empty());

        consumer.handle(payload(), channel, TAG);

        verify(fcmService, never()).send(anyString(), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── send devuelve false: ACK ──────────────────────────────────────────────

    @Test
    void handle_acksAfterSending_whenSendReturnsFalse() throws Exception {
        when(repository.getFcmToken(USER_ID)).thenReturn(Optional.of(TOKEN));
        when(fcmService.send(eq(TOKEN), anyString(), anyString())).thenReturn(false);

        consumer.handle(payload(), channel, TAG);

        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── send devuelve true: ACK ───────────────────────────────────────────────

    @Test
    void handle_acksAfterSending_whenSendReturnsTrue() throws Exception {
        when(repository.getFcmToken(USER_ID)).thenReturn(Optional.of(TOKEN));
        when(fcmService.send(eq(TOKEN), anyString(), anyString())).thenReturn(true);

        consumer.handle(payload(), channel, TAG);

        verify(fcmService).send(eq(TOKEN), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── Firestore caído: NACK ─────────────────────────────────────────────────

    @Test
    void handle_nacksWithoutRequeue_whenFirestoreThrows() throws Exception {
        when(repository.getFcmToken(USER_ID))
                .thenThrow(new RuntimeException("Firestore connection refused"));

        consumer.handle(payload(), channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    // ── payloads inválidos: NACK ──────────────────────────────────────────────

    @Test
    void handle_nacksWithoutRequeue_whenPayloadIsMalformed() throws Exception {
        consumer.handle("{bad json}", channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test
    void handle_nacksWithoutRequeue_whenUserIdIsBlank() throws Exception {
        String blankUserPayload = """
                {"eventType":"streak_broken","userId":"  ","groupId":"grp1",
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;

        consumer.handle(blankUserPayload, channel, TAG);

        verify(repository, never()).getFcmToken(anyString());
        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }
}
