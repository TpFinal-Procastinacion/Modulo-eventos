package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.ChallengeStatusCache;
import com.mtn.eventos.event.ChallengeStartedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Detecta desafios que pasan a "active": uno creado ya activo (ADDED despues de la carga inicial)
 * o uno existente cuyo status cambia a "active".
 *
 * Lleva su propio estado previo en vez de compartir {@link ChallengeStatusCache} con
 * {@link ChallengeEndedListener}: si ambos escribieran el mismo cache, el que corre segundo
 * veria el status ya actualizado y nunca detectaria la transicion.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeStartedListener {

    private static final String ACTIVE = "active";

    private final EventPublisher eventPublisher;
    private final Map<String, String> statuses = new ConcurrentHashMap<>();
    private final AtomicBoolean initialSnapshotProcessed = new AtomicBoolean(false);

    public ListenerRegistration register(Firestore firestore) {
        return firestore.collectionGroup("challenges").addSnapshotListener(this::onEvent);
    }

    void onEvent(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de challenge_started perdio la suscripcion a Firestore: "
                            + "exceptionType={}, exceptionMessage={}",
                    error.getClass().getSimpleName(), error.getMessage());
            return;
        }

        // El primer snapshot trae todos los documentos existentes como ADDED: solo siembra estado.
        boolean initial = !initialSnapshotProcessed.get();
        for (DocumentChange change : snapshot.getDocumentChanges()) {
            try {
                processChange(change, initial);
            } catch (RuntimeException ex) {
                log.warn("Error procesando cambio de challenge: exceptionType={}, exceptionMessage={}",
                        ex.getClass().getSimpleName(), ex.getMessage());
            }
        }
        initialSnapshotProcessed.set(true);
    }

    private void processChange(DocumentChange change, boolean initial) {
        String groupId = ChallengeEndedListener.extractGroupId(change.getDocument());
        String challengeId = change.getDocument().getId();
        String key = ChallengeStatusCache.keyOf(groupId, challengeId);
        String status = change.getDocument().getString("status");

        switch (change.getType()) {
            case ADDED -> {
                if (status != null) {
                    statuses.put(key, status);
                }
                if (!initial && ACTIVE.equals(status)) {
                    publish(groupId, challengeId);
                }
            }
            case MODIFIED -> {
                if (status == null) {
                    log.debug("status ausente en MODIFIED, se excluye: groupId={}, challengeId={}",
                            groupId, challengeId);
                    return;
                }
                String previous = statuses.put(key, status);
                if (ACTIVE.equals(status) && !ACTIVE.equals(previous)) {
                    publish(groupId, challengeId);
                }
            }
            case REMOVED -> statuses.remove(key);
            default -> {
                // no-op: DocumentChange.Type no tiene mas valores que ADDED/MODIFIED/REMOVED
            }
        }
    }

    private void publish(String groupId, String challengeId) {
        log.info("Inicio de desafio detectado: groupId={}, challengeId={}", groupId, challengeId);
        eventPublisher.publishChallengeStarted(new ChallengeStartedEvent(
                groupId, challengeId, DateTimeFormatter.ISO_INSTANT.format(Instant.now())));
    }
}
