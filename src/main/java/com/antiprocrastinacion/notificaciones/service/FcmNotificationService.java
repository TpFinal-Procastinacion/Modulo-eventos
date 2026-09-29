package com.antiprocrastinacion.notificaciones.service;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.Notification;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class FcmNotificationService {

    public boolean send(String fcmToken, String title, String body) {
        try {
            Message message = Message.builder()
                    .setNotification(Notification.builder()
                            .setTitle(title)
                            .setBody(body)
                            .build())
                    .setToken(fcmToken)
                    .build();
            FirebaseMessaging.getInstance().send(message);
            return true;
        } catch (FirebaseMessagingException ex) {
            MessagingErrorCode code = ex.getMessagingErrorCode();
            if (MessagingErrorCode.UNREGISTERED.equals(code)) {
                log.warn("FCM token unregistered token={}", fcmToken);
            } else if (MessagingErrorCode.INVALID_ARGUMENT.equals(code)) {
                log.warn("FCM invalid token format token={}", fcmToken);
            } else {
                log.warn("FCM send failed token={} error={}", fcmToken, ex.getMessage());
            }
            return false;
        } catch (Exception ex) {
            log.error("FCM unexpected error token={} error={}", fcmToken, ex.getMessage());
            return false;
        }
    }
}
