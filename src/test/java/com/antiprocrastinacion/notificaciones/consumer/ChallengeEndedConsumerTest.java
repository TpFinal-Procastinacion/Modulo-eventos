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
class ChallengeEndedConsumerTest {

    @Mock private FirestoreReadRepository repository;
    @Mock private FcmNotificationService   fcmService;
    @Mock private Channel                  channel;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ChallengeEndedConsumer consumer;

    private static final long   TAG          = 1L;
    private static final String GROUP_ID     = "grp1";
    private static final String CHALLENGE_ID = "ch1";
    private static final String WINNER_ID    = "uid-winner";
    private static final String WINNER_TOKEN = "token-winner";

    @BeforeEach
    void setUp() {
        consumer = new ChallengeEndedConsumer(repository, fcmService, objectMapper);
    }

    private String payload() {
        return """
                {"eventType":"challenge_ended","groupId":"grp1","challengeId":"ch1",
                 "timestamp":"2024-01-01T00:00:00Z"}
                """;
    }

    // ── tres casos de ACK sin envío ──────────────────────────────────────────

    @Test
    void handle_acksWithoutNotifying_whenWinnerFieldIsNull() throws Exception {
        // el documento del desafío existe pero el campo winner es null/blank
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID)).thenReturn(Optional.empty());

        consumer.handle(payload(), channel, TAG);

        verify(repository, never()).getFcmToken(anyString());
        verify(fcmService, never()).send(anyString(), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void handle_acksWithoutNotifying_whenChallengeDocumentDoesNotExist() throws Exception {
        // el documento del desafío no existe en Firestore
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID)).thenReturn(Optional.empty());

        consumer.handle(payload(), channel, TAG);

        verify(repository, never()).getFcmToken(anyString());
        verify(fcmService, never()).send(anyString(), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void handle_acksWithoutSending_whenWinnerHasNoFcmToken() throws Exception {
        // el ganador existe en Firestore pero no tiene FCM token registrado
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID)).thenReturn(Optional.of(WINNER_ID));
        when(repository.getFcmToken(WINNER_ID)).thenReturn(Optional.empty());

        consumer.handle(payload(), channel, TAG);

        verify(fcmService, never()).send(anyString(), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── envío exitoso y fallido ───────────────────────────────────────────────

    @Test
    void handle_acksAfterSending_whenSendReturnsTrue() throws Exception {
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID)).thenReturn(Optional.of(WINNER_ID));
        when(repository.getFcmToken(WINNER_ID)).thenReturn(Optional.of(WINNER_TOKEN));
        when(fcmService.send(eq(WINNER_TOKEN), anyString(), anyString())).thenReturn(true);

        consumer.handle(payload(), channel, TAG);

        verify(fcmService).send(eq(WINNER_TOKEN), anyString(), anyString());
        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void handle_acksAfterSending_whenSendReturnsFalse() throws Exception {
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID)).thenReturn(Optional.of(WINNER_ID));
        when(repository.getFcmToken(WINNER_ID)).thenReturn(Optional.of(WINNER_TOKEN));
        when(fcmService.send(eq(WINNER_TOKEN), anyString(), anyString())).thenReturn(false);

        consumer.handle(payload(), channel, TAG);

        verify(channel).basicAck(TAG, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    // ── fallas sistémicas: NACK inmediato ─────────────────────────────────────

    @Test
    void handle_nacksWithoutRequeue_whenGetChallengeWinnerThrows() throws Exception {
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID))
                .thenThrow(new RuntimeException("Firestore connection timeout"));

        consumer.handle(payload(), channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test
    void handle_nacksWithoutRequeue_whenGetFcmTokenThrows() throws Exception {
        when(repository.getChallengeWinner(GROUP_ID, CHALLENGE_ID)).thenReturn(Optional.of(WINNER_ID));
        when(repository.getFcmToken(WINNER_ID))
                .thenThrow(new RuntimeException("Firestore connection timeout"));

        consumer.handle(payload(), channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }

    // ── payload inválido ──────────────────────────────────────────────────────

    @Test
    void handle_nacksWithoutRequeue_whenPayloadIsMalformed() throws Exception {
        consumer.handle("{bad json}", channel, TAG);

        verify(channel).basicNack(TAG, false, false);
        verify(channel, never()).basicAck(anyLong(), anyBoolean());
    }
}
