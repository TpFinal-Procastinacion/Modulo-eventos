package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.event.MemberJoinedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

/**
 * Detecta altas en groups/{groupId}.participants y conserva los grupos del esquema anterior.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemberJoinedListener {

    private final EventPublisher eventPublisher;
    private final AtomicBoolean initialSnapshotProcessed = new AtomicBoolean(false);
    private final Map<String, Set<String>> participantsByGroup = new HashMap<>();
    private boolean initialGroupsProcessed;

    public ListenerRegistration register(Firestore firestore) {
        ListenerRegistration groups = firestore.collection("groups").addSnapshotListener(this::onGroups);
        ListenerRegistration legacy = firestore.collectionGroup("members").addSnapshotListener(this::onEvent);
        return () -> {
            groups.remove();
            legacy.remove();
        };
    }

    synchronized void onGroups(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de participants perdio la suscripcion a Firestore", error);
            return;
        }
        for (DocumentChange change : snapshot.getDocumentChanges()) {
            DocumentSnapshot group = change.getDocument();
            String groupId = group.getId();
            if (change.getType() == DocumentChange.Type.REMOVED) {
                participantsByGroup.remove(groupId);
                continue;
            }
            if (!(group.get("participants") instanceof List<?> references)) {
                participantsByGroup.remove(groupId);
                continue;
            }
            Set<String> current = references.stream()
                    .filter(DocumentReference.class::isInstance)
                    .map(DocumentReference.class::cast)
                    .map(DocumentReference::getId)
                    .collect(Collectors.toSet());
            Set<String> previous = participantsByGroup.put(groupId, current);
            if (!initialGroupsProcessed) {
                continue;
            }
            if (previous == null) {
                String creator = group.getString("creatorUid");
                previous = creator == null ? Set.of() : Set.of(creator);
            }
            for (String userId : current) {
                if (!previous.contains(userId)) {
                    publishJoined(groupId, userId);
                }
            }
        }
        initialGroupsProcessed = true;
    }

    void onEvent(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de member_joined perdio la suscripcion a Firestore: "
                            + "exceptionType={}, exceptionMessage={}",
                    error.getClass().getSimpleName(), error.getMessage());
            return;
        }

        // El primer snapshot trae a todos los miembros existentes como ADDED: no son altas nuevas.
        if (initialSnapshotProcessed.compareAndSet(false, true)) {
            log.debug("Carga inicial de members ignorada: count={}", snapshot.getDocumentChanges().size());
            return;
        }

        for (DocumentChange change : snapshot.getDocumentChanges()) {
            if (change.getType() != DocumentChange.Type.ADDED) {
                continue;
            }
            try {
                DocumentSnapshot member = change.getDocument();
                DocumentReference parent = member.getReference().getParent().getParent();
                if (parent != null && parent.get().get().get("participants") == null) {
                    publishJoined(parent.getId(), member.getId());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException | RuntimeException ex) {
                log.warn("Error procesando alta de miembro del esquema anterior", ex);
            }
        }
    }

    private void publishJoined(String groupId, String userId) {
        log.info("Alta de miembro detectada: userId={}, groupId={}", userId, groupId);
        eventPublisher.publishMemberJoined(new MemberJoinedEvent(
                groupId, userId, DateTimeFormatter.ISO_INSTANT.format(Instant.now())));
    }
}
