package com.mtn.eventos.listener;

import com.google.cloud.firestore.CollectionGroup;
import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QueryDocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.GroupRankingCache;
import com.mtn.eventos.event.RankingChangedEvent;
import com.mtn.eventos.event.RankingEntry;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RankingChangedListenerTest {

    private GroupRankingCache groupRankingCache;
    private EventPublisher eventPublisher;
    private RankingChangedListener listener;

    @BeforeEach
    void setUp() {
        groupRankingCache = new GroupRankingCache();
        eventPublisher = mock(EventPublisher.class);
        listener = new RankingChangedListener(groupRankingCache, eventPublisher);
    }

    // ---- TASK-E018: extraccion de path y siembra (ADDED/REMOVED) ----

    @Test
    void extractGroupIdReadsItFromTheDocumentPath() {
        QueryDocumentSnapshot document = mockMemberDocument("g1", "u1");

        assertThat(RankingChangedListener.extractGroupId(document)).isEqualTo("g1");
        assertThat(document.getId()).isEqualTo("u1");
    }

    @Test
    void addedWithRankSeedsCacheAndDoesNotPublish() {
        listener.onEvent(snapshotOf(change(DocumentChange.Type.ADDED, "g1", "u1", 3L)), null);

        assertThat(groupRankingCache.snapshot("g1")).containsExactly(entry("u1", 3));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addedWithoutRankDoesNotSeedCacheAndDoesNotPublish() {
        listener.onEvent(snapshotOf(change(DocumentChange.Type.ADDED, "g1", "u1", null)), null);

        assertThat(groupRankingCache.snapshot("g1")).isEmpty();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void removedRemovesFromCacheAndDoesNotPublish() {
        groupRankingCache.put("g1", "u1", 3);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.REMOVED, "g1", "u1", null)), null);

        assertThat(groupRankingCache.snapshot("g1")).isEmpty();
        verifyNoInteractions(eventPublisher);
    }

    // ---- TASK-E019: condicion de disparo y agrupacion por grupo ----

    @Test
    void modifiedWithSameRankDoesNotPublish() {
        groupRankingCache.put("g1", "u1", 3);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "u1", 3L)), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void modifiedWithDifferentRankPublishesOnceWithPreviousAndNewRanking() {
        groupRankingCache.put("g1", "u1", 3);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "u1", 5L)), null);

        RankingChangedEvent event = capturePublishedEvent();
        assertThat(event.getGroupId()).isEqualTo("g1");
        assertThat(event.getPreviousRanking()).containsExactly(new RankingEntry("u1", 3));
        assertThat(event.getNewRanking()).containsExactly(new RankingEntry("u1", 5));
    }

    @Test
    void callbackWithTwoGroupsOnlyPublishesForTheOneWithARealChangeWithoutMixingMembers() {
        groupRankingCache.put("g1", "u1", 3);
        groupRankingCache.put("g2", "u2", 7);

        QuerySnapshot snapshot = snapshotOf(
                change(DocumentChange.Type.MODIFIED, "g1", "u1", 5L),
                change(DocumentChange.Type.MODIFIED, "g2", "u2", 7L));

        listener.onEvent(snapshot, null);

        verify(eventPublisher, times(1)).publishRankingChanged(any());
        RankingChangedEvent event = capturePublishedEvent();
        assertThat(event.getGroupId()).isEqualTo("g1");
        assertThat(event.getNewRanking()).extracting(RankingEntry::getUserId).containsExactly("u1");
    }

    @Test
    void twoMembersOfTheSameGroupBothChangedResultInOnePublishWithBothChangesReflected() {
        groupRankingCache.put("g1", "u1", 3);
        groupRankingCache.put("g1", "u2", 8);

        QuerySnapshot snapshot = snapshotOf(
                change(DocumentChange.Type.MODIFIED, "g1", "u1", 1L),
                change(DocumentChange.Type.MODIFIED, "g1", "u2", 2L));

        listener.onEvent(snapshot, null);

        verify(eventPublisher, times(1)).publishRankingChanged(any());
        RankingChangedEvent event = capturePublishedEvent();
        assertThat(event.getNewRanking()).containsExactlyInAnyOrder(
                new RankingEntry("u1", 1), new RankingEntry("u2", 2));
    }

    @Test
    void exceptionProcessingOneDocumentDoesNotStopProcessingTheRestOfTheCallback() {
        groupRankingCache.put("g1", "u2", 3);

        QuerySnapshot snapshot = snapshotOf(
                changeWithThrowingRank("g1", "u1"),
                change(DocumentChange.Type.MODIFIED, "g1", "u2", 9L));

        listener.onEvent(snapshot, null);

        verify(eventPublisher, times(1)).publishRankingChanged(any());
    }

    // ---- TASK-E020: arranque y register ----

    @Test
    void startupWithTenExistingGroupsSeedsCacheWithoutPublishingAnything() {
        List<DocumentChange> changes = new ArrayList<>();
        for (int g = 0; g < 10; g++) {
            String groupId = "g" + g;
            for (int u = 0; u < 3; u++) {
                changes.add(change(DocumentChange.Type.ADDED, groupId, "u" + u, (long) u));
            }
        }

        listener.onEvent(snapshotOf(changes.toArray(new DocumentChange[0])), null);

        verifyNoInteractions(eventPublisher);
        assertThat(groupRankingCache.snapshot("g0")).hasSize(3);
        assertThat(groupRankingCache.snapshot("g9")).hasSize(3);
    }

    @Test
    void registerSubscribesToMembersCollectionGroupExactlyOnceAndReturnsTheRegistration() {
        Firestore firestore = mock(Firestore.class);
        CollectionGroup collectionGroup = mock(CollectionGroup.class);
        ListenerRegistration registration = mock(ListenerRegistration.class);
        when(firestore.collectionGroup("members")).thenReturn(collectionGroup);
        when(collectionGroup.addSnapshotListener(any())).thenReturn(registration);

        ListenerRegistration result = listener.register(firestore);

        verify(firestore, times(1)).collectionGroup("members");
        verify(collectionGroup, times(1)).addSnapshotListener(any());
        assertThat(result).isSameAs(registration);
    }

    // ---- corte de conexion de Firestore ----

    @Test
    void listenerErrorDoesNotThrowAndNeverTouchesThePublisher() {
        FirestoreException error = mock(FirestoreException.class);
        when(error.getMessage()).thenReturn("conexion perdida");

        listener.onEvent(null, error);

        verifyNoInteractions(eventPublisher);
    }

    // ---- helpers ----

    private RankingChangedEvent capturePublishedEvent() {
        ArgumentCaptor<RankingChangedEvent> captor = ArgumentCaptor.forClass(RankingChangedEvent.class);
        verify(eventPublisher).publishRankingChanged(captor.capture());
        return captor.getValue();
    }

    private static QuerySnapshot snapshotOf(DocumentChange... changes) {
        QuerySnapshot snapshot = mock(QuerySnapshot.class);
        when(snapshot.getDocumentChanges()).thenReturn(List.of(changes));
        return snapshot;
    }

    private static DocumentChange change(DocumentChange.Type type, String groupId, String userId, Long rank) {
        QueryDocumentSnapshot document = mockMemberDocument(groupId, userId);
        when(document.getLong("rank")).thenReturn(rank);
        return mockChange(type, document);
    }

    private static DocumentChange changeWithThrowingRank(String groupId, String userId) {
        QueryDocumentSnapshot document = mockMemberDocument(groupId, userId);
        when(document.getLong("rank")).thenThrow(new RuntimeException("boom"));
        return mockChange(DocumentChange.Type.MODIFIED, document);
    }

    private static DocumentChange mockChange(DocumentChange.Type type, QueryDocumentSnapshot document) {
        DocumentChange change = mock(DocumentChange.class);
        when(change.getType()).thenReturn(type);
        when(change.getDocument()).thenReturn(document);
        return change;
    }

    private static QueryDocumentSnapshot mockMemberDocument(String groupId, String userId) {
        DocumentReference groupDoc = mock(DocumentReference.class);
        when(groupDoc.getId()).thenReturn(groupId);

        CollectionReference membersCollection = mock(CollectionReference.class);
        when(membersCollection.getParent()).thenReturn(groupDoc);

        DocumentReference memberDoc = mock(DocumentReference.class);
        when(memberDoc.getParent()).thenReturn(membersCollection);

        QueryDocumentSnapshot document = mock(QueryDocumentSnapshot.class);
        when(document.getId()).thenReturn(userId);
        when(document.getReference()).thenReturn(memberDoc);
        return document;
    }
}
