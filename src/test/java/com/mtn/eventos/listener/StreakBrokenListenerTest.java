package com.mtn.eventos.listener;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.api.core.ApiFutures;
import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreException;
import com.google.cloud.firestore.ListenerRegistration;
import com.google.cloud.firestore.QueryDocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;
import com.mtn.eventos.cache.StreakCache;
import com.mtn.eventos.event.StreakBrokenEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StreakBrokenListenerTest {

    private StreakCache streakCache;
    private EventPublisher eventPublisher;
    private StreakBrokenListener listener;
    private Logger streakBrokenLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        streakCache = new StreakCache();
        eventPublisher = mock(EventPublisher.class);
        listener = new StreakBrokenListener(streakCache, eventPublisher);

        streakBrokenLogger = (Logger) LoggerFactory.getLogger(StreakBrokenListener.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        streakBrokenLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        streakBrokenLogger.detachAppender(logAppender);
    }

    // ---- siembra (ADDED/REMOVED) ----

    @Test
    void addedWithStreakDaysSeedsCacheAndDoesNotPublish() {
        listener.onEvent(snapshotOf(change(DocumentChange.Type.ADDED, "u1", 5L, List.of("g1"))), null);

        assertThat(streakCache.get("u1")).isEqualTo(5);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addedWithoutStreakDaysDoesNotSeedCacheAndDoesNotPublish() {
        listener.onEvent(snapshotOf(change(DocumentChange.Type.ADDED, "u1", null, List.of("g1"))), null);

        assertThat(streakCache.get("u1")).isNull();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void removedRemovesFromCacheAndDoesNotPublish() {
        streakCache.put("u1", 5);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.REMOVED, "u1", null, null)), null);

        assertThat(streakCache.get("u1")).isNull();
        verifyNoInteractions(eventPublisher);
    }

    // ---- condicion de disparo (TASK-E023) ----

    @Test
    void modifiedWithStreakDaysEqualToCachedDoesNotPublish() {
        streakCache.put("u1", 5);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 5L, List.of("g1"))), null);

        verifyNoInteractions(eventPublisher);
        assertThat(streakCache.get("u1")).isEqualTo(5);
    }

    @Test
    void modifiedWithStreakDaysHigherThanCachedDoesNotPublish() {
        streakCache.put("u1", 5);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 8L, List.of("g1"))), null);

        verifyNoInteractions(eventPublisher);
        assertThat(streakCache.get("u1")).isEqualTo(8);
    }

    @Test
    void modifiedWithoutStreakDaysDoesNotUpdateCacheAndDoesNotPublish() {
        streakCache.put("u1", 5);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", null, List.of("g1"))), null);

        assertThat(streakCache.get("u1")).isEqualTo(5);
        verifyNoInteractions(eventPublisher);
    }

    // ---- fan-out con timestamp compartido ----

    @Test
    void modifiedWithLowerStreakDaysAndTwoGroupsPublishesTwiceWithTheExactSameTimestamp() {
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 5L, List.of("g1", "g2"))), null);

        ArgumentCaptor<StreakBrokenEvent> captor = ArgumentCaptor.forClass(StreakBrokenEvent.class);
        verify(eventPublisher, times(2)).publishStreakBroken(captor.capture());
        List<StreakBrokenEvent> events = captor.getAllValues();

        assertThat(events).extracting(StreakBrokenEvent::getUserId).containsOnly("u1");
        assertThat(events).extracting(StreakBrokenEvent::getGroupId).containsExactlyInAnyOrder("g1", "g2");

        String firstTimestamp = events.get(0).getTimestamp();
        String secondTimestamp = events.get(1).getTimestamp();
        assertThat(firstTimestamp).isNotBlank();
        assertThat(secondTimestamp).isEqualTo(firstTimestamp);

        assertThat(streakCache.get("u1")).isEqualTo(5);
    }

    // ---- sin grupos a notificar ----

    @Test
    void modifiedWithLowerStreakDaysAndEmptyGroupsDoesNotPublishAndLogsInfoNotWarnOrError() {
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 5L, List.of())), null);

        verifyNoInteractions(eventPublisher);
        assertThat(streakCache.get("u1")).isEqualTo(5);

        assertThat(logAppender.list)
                .anyMatch(event -> event.getLevel() == Level.INFO
                        && event.getFormattedMessage().contains("userId=u1"));
        assertThat(logAppender.list).noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
    }

    @Test
    void modifiedWithLowerStreakDaysAndNullGroupIdsDoesNotPublish() {
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 5L, null)), null);

        verifyNoInteractions(eventPublisher);
        assertThat(streakCache.get("u1")).isEqualTo(5);
    }

    // ---- aislamiento de fallos por documento ----

    @Test
    void exceptionProcessingOneUserDoesNotStopProcessingTheRestOfTheCallback() {
        streakCache.put("u2", 10);

        QuerySnapshot snapshot = snapshotOf(
                changeWithThrowingStreakDays("u1"),
                change(DocumentChange.Type.MODIFIED, "u2", 5L, List.of("g1")));

        listener.onEvent(snapshot, null);

        verify(eventPublisher, times(1)).publishStreakBroken(any());
    }

    // ---- corte de conexion de Firestore ----

    @Test
    void listenerErrorDoesNotThrowAndNeverTouchesThePublisher() {
        FirestoreException error = mock(FirestoreException.class);
        when(error.getMessage()).thenReturn("conexion perdida");

        listener.onEvent(null, error);

        verifyNoInteractions(eventPublisher);
    }

    // ---- TASK-E024: arranque y register ----

    @Test
    void startupWithExistingUsersSeedsCacheWithoutPublishingAnything() {
        List<DocumentChange> changes = List.of(
                change(DocumentChange.Type.ADDED, "u1", 3L, List.of("g1")),
                change(DocumentChange.Type.ADDED, "u2", 7L, List.of()));

        listener.onEvent(snapshotOf(changes.toArray(new DocumentChange[0])), null);

        verifyNoInteractions(eventPublisher);
        assertThat(streakCache.get("u1")).isEqualTo(3);
        assertThat(streakCache.get("u2")).isEqualTo(7);
    }

    @Test
    void registerSubscribesToUsersCollectionExactlyOnceAndReturnsTheRegistration() {
        Firestore firestore = mock(Firestore.class);
        CollectionReference usersCollection = mock(CollectionReference.class);
        ListenerRegistration registration = mock(ListenerRegistration.class);
        when(firestore.collection("users")).thenReturn(usersCollection);
        when(usersCollection.addSnapshotListener(any())).thenReturn(registration);

        ListenerRegistration result = listener.register(firestore);

        verify(firestore, times(1)).collection("users");
        verify(usersCollection, times(1)).addSnapshotListener(any());
        assertThat(result).isSameAs(registration);
    }

    // ---- fallback: grupos deducidos desde groups/{groupId}/members/{userId} ----

    @Test
    void withoutGroupIdsArrayPublishesOnlyForGroupsWhereUserIsMember() {
        registerWithGroups(Map.of("g1", true, "g2", false, "g3", true), "u1");
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 0L, null)), null);

        ArgumentCaptor<StreakBrokenEvent> captor = ArgumentCaptor.forClass(StreakBrokenEvent.class);
        verify(eventPublisher, times(2)).publishStreakBroken(captor.capture());
        assertThat(captor.getAllValues()).extracting(StreakBrokenEvent::getGroupId)
                .containsExactlyInAnyOrder("g1", "g3");
    }

    @Test
    void withoutGroupIdsAndNotMemberOfAnyGroupDoesNotPublish() {
        registerWithGroups(Map.of("g1", false), "u1");
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 0L, List.of())), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void groupIdsArrayTakesPrecedenceOverMembersLookup() {
        Firestore firestore = registerWithGroups(Map.of("g9", true), "u1");
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 0L, List.of("g1"))), null);

        ArgumentCaptor<StreakBrokenEvent> captor = ArgumentCaptor.forClass(StreakBrokenEvent.class);
        verify(eventPublisher).publishStreakBroken(captor.capture());
        assertThat(captor.getValue().getGroupId()).isEqualTo("g1");
        verify(firestore, times(0)).collection("groups");
    }

    @Test
    void membersLookupFailureDoesNotPublishAndDoesNotThrow() {
        Firestore firestore = mock(Firestore.class);
        CollectionReference usersCollection = mock(CollectionReference.class);
        when(firestore.collection("users")).thenReturn(usersCollection);
        when(firestore.collection("groups")).thenThrow(new RuntimeException("boom"));
        listener.register(firestore);
        streakCache.put("u1", 10);

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "u1", 0L, null)), null);

        verifyNoInteractions(eventPublisher);
    }

    /** Registra el listener contra un Firestore falso con los grupos dados (groupId -> userId es miembro). */
    private Firestore registerWithGroups(Map<String, Boolean> groups, String userId) {
        Firestore firestore = mock(Firestore.class);
        CollectionReference usersCollection = mock(CollectionReference.class);
        when(firestore.collection("users")).thenReturn(usersCollection);

        CollectionReference groupsCollection = mock(CollectionReference.class);
        when(firestore.collection("groups")).thenReturn(groupsCollection);

        List<DocumentReference> groupRefs = new ArrayList<>();
        groups.forEach((groupId, isMember) -> {
            DocumentSnapshot memberSnapshot = mock(DocumentSnapshot.class);
            when(memberSnapshot.exists()).thenReturn(isMember);
            DocumentReference memberRef = mock(DocumentReference.class);
            when(memberRef.get()).thenReturn(ApiFutures.immediateFuture(memberSnapshot));
            CollectionReference membersCollection = mock(CollectionReference.class);
            when(membersCollection.document(userId)).thenReturn(memberRef);
            DocumentReference groupRef = mock(DocumentReference.class);
            when(groupRef.getId()).thenReturn(groupId);
            when(groupRef.collection("members")).thenReturn(membersCollection);
            groupRefs.add(groupRef);
        });
        when(groupsCollection.listDocuments()).thenReturn(groupRefs);

        listener.register(firestore);
        return firestore;
    }

    // ---- helpers ----

    private static QuerySnapshot snapshotOf(DocumentChange... changes) {
        QuerySnapshot snapshot = mock(QuerySnapshot.class);
        when(snapshot.getDocumentChanges()).thenReturn(List.of(changes));
        return snapshot;
    }

    private static DocumentChange change(DocumentChange.Type type, String userId, Long streakDays, List<String> groupIds) {
        QueryDocumentSnapshot document = mock(QueryDocumentSnapshot.class);
        when(document.getId()).thenReturn(userId);
        when(document.getLong("streakDays")).thenReturn(streakDays);
        when(document.get("groupIds")).thenReturn(groupIds);

        return mockChange(type, document);
    }

    private static DocumentChange changeWithThrowingStreakDays(String userId) {
        QueryDocumentSnapshot document = mock(QueryDocumentSnapshot.class);
        when(document.getId()).thenReturn(userId);
        when(document.getLong("streakDays")).thenThrow(new RuntimeException("boom"));

        return mockChange(DocumentChange.Type.MODIFIED, document);
    }

    private static DocumentChange mockChange(DocumentChange.Type type, QueryDocumentSnapshot document) {
        DocumentChange change = mock(DocumentChange.class);
        when(change.getType()).thenReturn(type);
        when(change.getDocument()).thenReturn(document);
        return change;
    }
}
