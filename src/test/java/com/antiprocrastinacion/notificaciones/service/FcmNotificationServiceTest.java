package com.antiprocrastinacion.notificaciones.service;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class FcmNotificationServiceTest {

    private MockedStatic<FirebaseMessaging> staticMessaging;
    private FirebaseMessaging messagingMock;
    private FcmNotificationService service;

    @BeforeEach
    void setUp() {
        messagingMock = mock(FirebaseMessaging.class);
        staticMessaging = mockStatic(FirebaseMessaging.class);
        staticMessaging.when(FirebaseMessaging::getInstance).thenReturn(messagingMock);
        service = new FcmNotificationService();
    }

    @AfterEach
    void tearDown() {
        staticMessaging.close();
    }

    // ── caso exitoso ─────────────────────────────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void send_returnsTrue_andPassesCorrectMessageToFirebase_whenSuccessful() throws Exception {
        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        when(messagingMock.send(captor.capture())).thenReturn("projects/test/messages/abc");

        boolean result = service.send("fcm-token-xyz", "Título", "Cuerpo del mensaje");

        assertThat(result).isTrue();

        Message msg = captor.getValue();
        assertThat(ReflectionTestUtils.getField(msg, "token")).isEqualTo("fcm-token-xyz");

        Object notification = ReflectionTestUtils.getField(msg, "notification");
        assertThat(ReflectionTestUtils.getField(notification, "title")).isEqualTo("Título");
        assertThat(ReflectionTestUtils.getField(notification, "body")).isEqualTo("Cuerpo del mensaje");

        // no data payload adicional
        Map<String, String> data = (Map<String, String>) ReflectionTestUtils.getField(msg, "data");
        assertThat(data).isNullOrEmpty();
    }

    // ── errores de FCM: cada tipo en su propio test ──────────────────────────

    @Test
    void send_returnsFalse_andDoesNotThrow_whenTokenIsUnregistered() throws Exception {
        FirebaseMessagingException ex = mock(FirebaseMessagingException.class);
        when(ex.getMessagingErrorCode()).thenReturn(MessagingErrorCode.UNREGISTERED);
        when(messagingMock.send(any(Message.class))).thenThrow(ex);

        boolean result = service.send("revoked-token", "T", "B");

        assertThat(result).isFalse();
    }

    @Test
    void send_returnsFalse_andDoesNotThrow_whenTokenHasInvalidArgument() throws Exception {
        FirebaseMessagingException ex = mock(FirebaseMessagingException.class);
        when(ex.getMessagingErrorCode()).thenReturn(MessagingErrorCode.INVALID_ARGUMENT);
        when(messagingMock.send(any(Message.class))).thenThrow(ex);

        boolean result = service.send("malformed-token", "T", "B");

        assertThat(result).isFalse();
    }

    @Test
    void send_returnsFalse_andDoesNotThrow_whenQuotaExceeded() throws Exception {
        FirebaseMessagingException ex = mock(FirebaseMessagingException.class);
        when(ex.getMessagingErrorCode()).thenReturn(MessagingErrorCode.QUOTA_EXCEEDED);
        when(ex.getMessage()).thenReturn("Quota exceeded for this project");
        when(messagingMock.send(any(Message.class))).thenThrow(ex);

        boolean result = service.send("valid-token", "T", "B");

        assertThat(result).isFalse();
    }

    // ── error inesperado (catch Exception) ───────────────────────────────────

    @Test
    void send_returnsFalse_andDoesNotThrow_whenUnexpectedExceptionOccurs() throws Exception {
        when(messagingMock.send(any(Message.class)))
                .thenThrow(new NullPointerException("sdk-internal-bug"));

        boolean result = service.send("any-token", "T", "B");

        assertThat(result).isFalse();
    }
}
