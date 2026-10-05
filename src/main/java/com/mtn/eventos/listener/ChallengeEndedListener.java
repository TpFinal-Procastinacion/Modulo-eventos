package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QueryDocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.ChallengeStatusCache;
import com.mtn.eventos.event.ChallengeEndedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;

@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeEndedListener {

    private static final String ACTIVE = "active";
    private static final String CLOSED = "closed";

    private final ChallengeStatusCache challengeStatusCache;
    private final EventPublisher eventPublisher;

    public ListenerRegistration register(Firestore firestore) {
        return firestore.collectionGroup("challenges").addSnapshotListener(this::onEvent);
    }

    void onEvent(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de challenge_ended perdio la suscripcion a Firestore: "
                            + "exceptionType={}, exceptionMessage={}",
                    error.getClass().getSimpleName(), error.getMessage());
            return;
        }

        for (DocumentChange change : snapshot.getDocumentChanges()) {
            try {
                processChange(change);
            } catch (RuntimeException ex) {
                log.warn("Error procesando cambio de challenge: exceptionType={}, exceptionMessage={}",
                        ex.getClass().getSimpleName(), ex.getMessage());
            }
        }
    }

    private void processChange(DocumentChange change) {
        String groupId = extractGroupId(change.getDocument());
        String challengeId = change.getDocument().getId();
        String key = ChallengeStatusCache.keyOf(groupId, challengeId);

        switch (change.getType()) {
            case ADDED -> {
                String status = change.getDocument().getString("status");
                if (status != null) {
                    challengeStatusCache.put(key, status);
                    log.debug("Challenge sembrado en cache: groupId={}, challengeId={}, status={}",
                            groupId, challengeId, status);
                } else {
                    log.debug("Challenge sin status asignado, se excluye: groupId={}, challengeId={}",
                            groupId, challengeId);
                }
            }
            case REMOVED -> {
                challengeStatusCache.remove(key);
                log.debug("Challenge eliminado del cache: groupId={}, challengeId={}", groupId, challengeId);
            }
            case MODIFIED -> handleModified(groupId, challengeId, key, change);
            default -> {
                // no-op: DocumentChange.Type no tiene mas valores que ADDED/MODIFIED/REMOVED
            }
        }
    }

    private void handleModified(String groupId, String challengeId, String key, DocumentChange change) {
        String newStatus = change.getDocument().getString("status");
        if (newStatus == null) {
            log.debug("status ausente en MODIFIED, se excluye: groupId={}, challengeId={}", groupId, challengeId);
            return;
        }

        String cachedStatus = challengeStatusCache.get(key);
        challengeStatusCache.put(key, newStatus);

        if (ACTIVE.equals(cachedStatus) && CLOSED.equals(newStatus)) {
            log.info("Cierre de desafio detectado: groupId={}, challengeId={}", groupId, challengeId);
            eventPublisher.publishChallengeEnded(buildEvent(groupId, challengeId));
        } else {
            log.debug("Transicion de status sin disparo: groupId={}, challengeId={}, cachedStatus={}, newStatus={}",
                    groupId, challengeId, cachedStatus, newStatus);
        }
    }

    private ChallengeEndedEvent buildEvent(String groupId, String challengeId) {
        return new ChallengeEndedEvent(groupId, challengeId, DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
    }

    static String extractGroupId(QueryDocumentSnapshot document) {
        return document.getReference().getParent().getParent().getId();
    }
}
