package com.antiprocrastinacion.notificaciones.repository;

import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.util.Optional;
import java.util.concurrent.ExecutionException;

@Repository
@RequiredArgsConstructor
@Slf4j
public class FirestoreReadRepository {

    private final Firestore firestore;

    public Optional<String> getFcmToken(String userId) {
        try {
            DocumentSnapshot doc = firestore
                    .collection("users")
                    .document(userId)
                    .get().get();

            if (!doc.exists()) {
                log.warn("Firestore document not found userId={}", userId);
                return Optional.empty();
            }

            String token = doc.getString("fcmToken");

            if (token == null && !doc.contains("fcmToken")) {
                log.warn("FCM token absent userId={}", userId);
                return Optional.empty();
            }

            if (!StringUtils.hasText(token)) {
                log.warn("FCM token blank userId={}", userId);
                return Optional.empty();
            }

            return Optional.of(token);

        } catch (ExecutionException e) {
            throw new RuntimeException("Firestore read failed userId=" + userId, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Firestore read interrupted userId=" + userId, e);
        }
    }

    public Optional<String> getChallengeWinner(String groupId, String challengeId) {
        try {
            DocumentSnapshot doc = firestore
                    .collection("groups")
                    .document(groupId)
                    .collection("challenges")
                    .document(challengeId)
                    .get().get();

            if (!doc.exists()) {
                log.warn("Firestore challenge not found groupId={} challengeId={}", groupId, challengeId);
                return Optional.empty();
            }

            String winner = doc.getString("winner");

            if (winner == null && !doc.contains("winner")) {
                log.warn("Challenge winner absent groupId={} challengeId={}", groupId, challengeId);
                return Optional.empty();
            }

            if (!StringUtils.hasText(winner)) {
                log.warn("Challenge winner blank groupId={} challengeId={}", groupId, challengeId);
                return Optional.empty();
            }

            return Optional.of(winner);

        } catch (ExecutionException e) {
            throw new RuntimeException(
                    "Firestore read failed groupId=" + groupId + " challengeId=" + challengeId, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(
                    "Firestore read interrupted groupId=" + groupId + " challengeId=" + challengeId, e);
        }
    }
}
