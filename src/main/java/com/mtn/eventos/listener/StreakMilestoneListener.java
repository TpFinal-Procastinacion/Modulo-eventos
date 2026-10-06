package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.StreakCache;
import com.mtn.eventos.event.StreakMilestoneEvent;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Detecta cuando streakDays de un usuario alcanza un hito (7, 30, 100 o 365 dias).
 * Si un mismo cambio cruza varios hitos, publica solo el mayor.
 *
 * Lleva su propio estado previo en vez de compartir {@link StreakCache} con
 * {@link StreakBrokenListener}, por la misma razon que {@link ChallengeStartedListener}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StreakMilestoneListener {

    static final List<Integer> MILESTONES = List.of(7, 30, 100, 365);

    private final EventPublisher eventPublisher;
    private final Map<String, Integer> streaks = new ConcurrentHashMap<>();

    public ListenerRegistration register(Firestore firestore) {
        return firestore.collection("users").addSnapshotListener(this::onEvent);
    }

    void onEvent(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de streak_milestone perdio la suscripcion a Firestore: "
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
        Long streakDays = change.getDocument().getLong("streakDays");

        switch (change.getType()) {
            case ADDED -> {
                if (streakDays != null) {
                    streaks.put(userId, streakDays.intValue());
                }
            }
            case MODIFIED -> {
                if (streakDays == null) {
                    return;
                }
                Integer previous = streaks.put(userId, streakDays.intValue());
                if (previous == null) {
                    return;
                }
                Integer reached = highestMilestoneCrossed(previous, streakDays.intValue());
                if (reached != null) {
                    log.info("Hito de racha detectado: userId={}, streakDays={}", userId, reached);
                    eventPublisher.publishStreakMilestone(new StreakMilestoneEvent(
                            userId, reached, DateTimeFormatter.ISO_INSTANT.format(Instant.now())));
                }
            }
            case REMOVED -> streaks.remove(userId);
            default -> {
                // no-op: DocumentChange.Type no tiene mas valores que ADDED/MODIFIED/REMOVED
            }
        }
    }

    static Integer highestMilestoneCrossed(int previous, int current) {
        Integer reached = null;
        for (int milestone : MILESTONES) {
            if (previous < milestone && current >= milestone) {
                reached = milestone;
            }
        }
        return reached;
    }
}
