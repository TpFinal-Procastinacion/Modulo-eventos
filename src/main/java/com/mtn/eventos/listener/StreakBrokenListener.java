package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.StreakCache;
import com.mtn.eventos.event.StreakBrokenEvent;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class StreakBrokenListener {

    private final StreakCache streakCache;
    private final EventPublisher eventPublisher;

    public ListenerRegistration register(Firestore firestore) {
        return firestore.collection("users").addSnapshotListener(this::onEvent);
    }

    void onEvent(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de streak_broken perdio la suscripcion a Firestore: "
                            + "exceptionType={}, exceptionMessage={}",
                    error.getClass().getSimpleName(), error.getMessage());
            return;
        }

        for (DocumentChange change : snapshot.getDocumentChanges()) {
            try {
                processChange(change);
            } catch (RuntimeException ex) {
                log.warn("Error procesando cambio de usuario: exceptionType={}, exceptionMessage={}",
                        ex.getClass().getSimpleName(), ex.getMessage());
            }
        }
    }

    private void processChange(DocumentChange change) {
        String userId = change.getDocument().getId();

        switch (change.getType()) {
            case ADDED -> {
                Long streakDays = change.getDocument().getLong("streakDays");
                if (streakDays != null) {
                    streakCache.put(userId, streakDays.intValue());
                    log.debug("Usuario sembrado en cache: userId={}, streakDays={}", userId, streakDays);
                } else {
                    log.debug("Usuario sin streakDays asignado, se excluye: userId={}", userId);
                }
            }
            case REMOVED -> {
                streakCache.remove(userId);
                log.debug("Usuario eliminado del cache: userId={}", userId);
            }
            case MODIFIED -> handleModified(userId, change.getDocument());
            default -> {
                // no-op: DocumentChange.Type no tiene mas valores que ADDED/MODIFIED/REMOVED
            }
        }
    }

    private void handleModified(String userId, DocumentSnapshot document) {
        Long newStreakDays = document.getLong("streakDays");
        if (newStreakDays == null) {
            log.debug("streakDays ausente en MODIFIED, se excluye: userId={}", userId);
            return;
        }

        Integer cachedStreakDays = streakCache.get(userId);
        streakCache.put(userId, newStreakDays.intValue());

        if (cachedStreakDays == null || newStreakDays >= cachedStreakDays) {
            log.debug("Sin baja de racha: userId={}, cachedStreakDays={}, newStreakDays={}",
                    userId, cachedStreakDays, newStreakDays);
            return;
        }

        List<String> groupIds = readGroupIds(document);
        if (groupIds.isEmpty()) {
            log.info("Racha rota sin grupos a notificar: userId={}, newStreakDays={}", userId, newStreakDays);
            return;
        }

        String timestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now());
        log.info("Racha rota detectada: userId={}, cachedStreakDays={}, newStreakDays={}, groupCount={}",
                userId, cachedStreakDays, newStreakDays, groupIds.size());

        for (String groupId : groupIds) {
            eventPublisher.publishStreakBroken(new StreakBrokenEvent(userId, groupId, timestamp));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> readGroupIds(DocumentSnapshot document) {
        Object value = document.get("groupIds");
        return value == null ? List.of() : (List<String>) value;
    }
}
