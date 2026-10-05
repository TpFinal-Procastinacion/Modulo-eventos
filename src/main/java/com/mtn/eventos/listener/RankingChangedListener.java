package com.mtn.eventos.listener;

import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QueryDocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.GroupRankingCache;
import com.mtn.eventos.event.RankingChangedEvent;
import com.mtn.eventos.event.RankingEntry;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class RankingChangedListener {

    private final GroupRankingCache groupRankingCache;
    private final EventPublisher eventPublisher;

    public ListenerRegistration register(Firestore firestore) {
        return firestore.collectionGroup("members").addSnapshotListener(this::onEvent);
    }

    void onEvent(QuerySnapshot snapshot, FirestoreException error) {
        if (error != null) {
            log.error("El listener de ranking_changed perdio la suscripcion a Firestore: "
                            + "exceptionType={}, exceptionMessage={}",
                    error.getClass().getSimpleName(), error.getMessage());
            return;
        }

        Map<String, List<DocumentChange>> byGroup = new LinkedHashMap<>();
        for (DocumentChange change : snapshot.getDocumentChanges()) {
            String groupId = extractGroupId(change.getDocument());
            byGroup.computeIfAbsent(groupId, key -> new ArrayList<>()).add(change);
        }

        for (Map.Entry<String, List<DocumentChange>> entry : byGroup.entrySet()) {
            processGroup(entry.getKey(), entry.getValue());
        }
    }

    private void processGroup(String groupId, List<DocumentChange> changes) {
        Map<String, Integer> before = groupRankingCache.snapshot(groupId);
        boolean changed = false;

        for (DocumentChange change : changes) {
            try {
                changed |= applyMemberChange(groupId, change, before);
            } catch (RuntimeException ex) {
                log.warn("Error procesando cambio de miembro: groupId={}, exceptionType={}, exceptionMessage={}",
                        groupId, ex.getClass().getSimpleName(), ex.getMessage());
            }
        }

        if (changed) {
            Map<String, Integer> after = groupRankingCache.snapshot(groupId);
            log.info("Cambio de ranking detectado: groupId={}, previousSize={}, newSize={}",
                    groupId, before.size(), after.size());
            eventPublisher.publishRankingChanged(buildEvent(groupId, before, after));
        } else {
            log.debug("Callback de members procesado sin cambio de ranking real: groupId={}", groupId);
        }
    }

    private boolean applyMemberChange(String groupId, DocumentChange change, Map<String, Integer> before) {
        String userId = change.getDocument().getId();

        switch (change.getType()) {
            case ADDED -> {
                Long rank = change.getDocument().getLong("rank");
                if (rank != null) {
                    groupRankingCache.put(groupId, userId, rank.intValue());
                    log.debug("Miembro sembrado en cache: groupId={}, userId={}, rank={}", groupId, userId, rank);
                } else {
                    log.debug("Miembro sin rank asignado, se excluye: groupId={}, userId={}", groupId, userId);
                }
                return false;
            }
            case REMOVED -> {
                groupRankingCache.remove(groupId, userId);
                log.debug("Miembro eliminado del cache: groupId={}, userId={}", groupId, userId);
                return false;
            }
            case MODIFIED -> {
                Long newRank = change.getDocument().getLong("rank");
                if (newRank == null) {
                    log.debug("rank ausente en MODIFIED, se excluye: groupId={}, userId={}", groupId, userId);
                    return false;
                }
                Integer cachedRank = before.get(userId);
                groupRankingCache.put(groupId, userId, newRank.intValue());
                boolean triggers = cachedRank != null && newRank.intValue() != cachedRank;
                if (!triggers) {
                    log.debug("Sin cambio de rank real: groupId={}, userId={}, rank={}", groupId, userId, newRank);
                }
                return triggers;
            }
            default -> {
                return false;
            }
        }
    }

    private RankingChangedEvent buildEvent(String groupId, Map<String, Integer> before, Map<String, Integer> after) {
        return new RankingChangedEvent(
                groupId,
                toSortedEntries(before),
                toSortedEntries(after),
                DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
    }

    private static List<RankingEntry> toSortedEntries(Map<String, Integer> ranking) {
        return ranking.entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .map(entry -> new RankingEntry(entry.getKey(), entry.getValue()))
                .toList();
    }

    static String extractGroupId(QueryDocumentSnapshot document) {
        return document.getReference().getParent().getParent().getId();
    }
}
