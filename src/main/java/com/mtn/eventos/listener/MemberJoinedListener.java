package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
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
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Detecta miembros nuevos en un grupo: todo documento ADDED en /groups/{groupId}/members
 * que llegue despues de la carga inicial.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemberJoinedListener {

    private final EventPublisher eventPublisher;
    private final AtomicBoolean initialSnapshotProcessed = new AtomicBoolean(false);

    public ListenerRegistration register(Firestore firestore) {
        return firestore.collectionGroup("members").addSnapshotListener(this::onEvent);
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
                String groupId = RankingChangedListener.extractGroupId(change.getDocument());
                String userId = change.getDocument().getId();
                log.info("Alta de miembro detectada: userId={}, groupId={}", userId, groupId);
                eventPublisher.publishMemberJoined(new MemberJoinedEvent(
                        groupId, userId, DateTimeFormatter.ISO_INSTANT.format(Instant.now())));
            } catch (RuntimeException ex) {
                log.warn("Error procesando alta de miembro: exceptionType={}, exceptionMessage={}",
                        ex.getClass().getSimpleName(), ex.getMessage());
            }
        }
    }
}
