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
import com.mtn.eventos.cache.ChallengeStatusCache;
import com.mtn.eventos.event.ChallengeEndedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChallengeEndedListenerTest {

    private static final String KEY_G1_C1 = ChallengeStatusCache.keyOf("g1", "c1");

    private ChallengeStatusCache challengeStatusCache;
    private EventPublisher eventPublisher;
    private ChallengeEndedListener listener;

    @BeforeEach
    void setUp() {
        challengeStatusCache = new ChallengeStatusCache();
        eventPublisher = mock(EventPublisher.class);
        listener = new ChallengeEndedListener(challengeStatusCache, eventPublisher);
    }

    // ---- extraccion de path ----

    @Test
    void extractGroupIdReadsItFromTheDocumentPath() {
        QueryDocumentSnapshot document = mockChallengeDocument("g1", "c1");

        assertThat(ChallengeEndedListener.extractGroupId(document)).isEqualTo("g1");
        assertThat(document.getId()).isEqualTo("c1");
    }

    // ---- TASK-E021: condicion de disparo ----

    @Test
    void modifiedActiveToClosedPublishesExactlyOnceWithGroupIdAndChallengeId() {
        challengeStatusCache.put(KEY_G1_C1, "active");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "closed")), null);

        ChallengeEndedEvent event = capturePublishedEvent();
        assertThat(event.getGroupId()).isEqualTo("g1");
        assertThat(event.getChallengeId()).isEqualTo("c1");
        assertThat(event.getTimestamp()).isNotBlank();
    }

    // ---- lista completa de casos que NO disparan (spec del modulo §4.2) ----

    @Test
    void addedWithStatusAlreadyClosedOnlySeedsCacheAndDoesNotPublish() {
        listener.onEvent(snapshotOf(change(DocumentChange.Type.ADDED, "g1", "c1", "closed")), null);

        assertThat(challengeStatusCache.get(KEY_G1_C1)).isEqualTo("closed");
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void addedWithoutStatusDoesNotSeedCacheAndDoesNotPublish() {
        listener.onEvent(snapshotOf(change(DocumentChange.Type.ADDED, "g1", "c1", null)), null);

        assertThat(challengeStatusCache.get(KEY_G1_C1)).isNull();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void modifiedFromUpcomingToActiveDoesNotPublish() {
        challengeStatusCache.put(KEY_G1_C1, "upcoming");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "active")), null);

        verifyNoInteractions(eventPublisher);
        assertThat(challengeStatusCache.get(KEY_G1_C1)).isEqualTo("active");
    }

    @Test
    void modifiedFromActiveToCancelledDoesNotPublish() {
        challengeStatusCache.put(KEY_G1_C1, "active");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "cancelled")), null);

        verifyNoInteractions(eventPublisher);
        assertThat(challengeStatusCache.get(KEY_G1_C1)).isEqualTo("cancelled");
    }

    @Test
    void modifiedFromClosedToActiveReopeningDoesNotPublish() {
        challengeStatusCache.put(KEY_G1_C1, "closed");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "active")), null);

        verifyNoInteractions(eventPublisher);
        assertThat(challengeStatusCache.get(KEY_G1_C1)).isEqualTo("active");
    }

    @Test
    void modifiedWhereAnUnrelatedFieldChangedButStatusStayedTheSameDoesNotPublish() {
        // Simula un MODIFIED disparado porque cambio winner/finalRanking/dailyLimitMin/etc,
        // pero el campo status leido es identico al cacheado: no hay forma de que el listener
        // sepa "que" cambio en el documento, asi que la comparacion puntual de status ya cubre
        // este caso sin necesidad de inspeccionar el resto del documento.
        challengeStatusCache.put(KEY_G1_C1, "active");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "active")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void modifiedWithIdenticalStatusResendDoesNotPublish() {
        challengeStatusCache.put(KEY_G1_C1, "closed");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "closed")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void modifiedWithoutStatusDoesNotUpdateCacheAndDoesNotPublish() {
        challengeStatusCache.put(KEY_G1_C1, "active");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", null)), null);

        assertThat(challengeStatusCache.get(KEY_G1_C1)).isEqualTo("active");
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void removedRemovesFromCacheAndDoesNotPublish() {
        challengeStatusCache.put(KEY_G1_C1, "active");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.REMOVED, "g1", "c1", null)), null);

        assertThat(challengeStatusCache.get(KEY_G1_C1)).isNull();
        verifyNoInteractions(eventPublisher);
    }

    // ---- reapertura y nuevo cierre ----

    @Test
    void closeReopenAndCloseAgainProducesExactlyTwoEvents() {
        challengeStatusCache.put(KEY_G1_C1, "active");

        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "closed")), null);
        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "active")), null);
        listener.onEvent(snapshotOf(change(DocumentChange.Type.MODIFIED, "g1", "c1", "closed")), null);

        verify(eventPublisher, times(2)).publishChallengeEnded(any());
    }

    // ---- aislamiento de fallos por documento ----

    @Test
    void exceptionProcessingOneChallengeDoesNotStopProcessingTheRestOfTheCallback() {
        challengeStatusCache.put(ChallengeStatusCache.keyOf("g1", "c2"), "active");

        QuerySnapshot snapshot = snapshotOf(
                changeWithThrowingStatus("g1", "c1"),
                change(DocumentChange.Type.MODIFIED, "g1", "c2", "closed"));

        listener.onEvent(snapshot, null);

        verify(eventPublisher, times(1)).publishChallengeEnded(any());
    }

    // ---- corte de conexion de Firestore ----

    @Test
    void listenerErrorDoesNotThrowAndNeverTouchesThePublisher() {
        FirestoreException error = mock(FirestoreException.class);
        when(error.getMessage()).thenReturn("conexion perdida");

        listener.onEvent(null, error);

        verifyNoInteractions(eventPublisher);
    }

    // ---- TASK-E022: arranque y register ----

    @Test
    void startupWithExistingActiveAndClosedChallengesSeedsCacheWithoutPublishingAnything() {
        List<DocumentChange> changes = List.of(
                change(DocumentChange.Type.ADDED, "g1", "c1", "active"),
                change(DocumentChange.Type.ADDED, "g1", "c2", "closed"),
                change(DocumentChange.Type.ADDED, "g2", "c3", "upcoming"));

        listener.onEvent(snapshotOf(changes.toArray(new DocumentChange[0])), null);

        verifyNoInteractions(eventPublisher);
        assertThat(challengeStatusCache.get(ChallengeStatusCache.keyOf("g1", "c1"))).isEqualTo("active");
        assertThat(challengeStatusCache.get(ChallengeStatusCache.keyOf("g1", "c2"))).isEqualTo("closed");
        assertThat(challengeStatusCache.get(ChallengeStatusCache.keyOf("g2", "c3"))).isEqualTo("upcoming");
    }

    @Test
    void registerSubscribesToChallengesCollectionGroupExactlyOnceAndReturnsTheRegistration() {
        Firestore firestore = mock(Firestore.class);
        CollectionGroup collectionGroup = mock(CollectionGroup.class);
        ListenerRegistration registration = mock(ListenerRegistration.class);
        when(firestore.collectionGroup("challenges")).thenReturn(collectionGroup);
        when(collectionGroup.addSnapshotListener(any())).thenReturn(registration);

        ListenerRegistration result = listener.register(firestore);

        verify(firestore, times(1)).collectionGroup("challenges");
        verify(collectionGroup, times(1)).addSnapshotListener(any());
        assertThat(result).isSameAs(registration);
    }

    // ---- helpers ----

    private ChallengeEndedEvent capturePublishedEvent() {
        ArgumentCaptor<ChallengeEndedEvent> captor = ArgumentCaptor.forClass(ChallengeEndedEvent.class);
        verify(eventPublisher).publishChallengeEnded(captor.capture());
        return captor.getValue();
    }

    private static QuerySnapshot snapshotOf(DocumentChange... changes) {
        QuerySnapshot snapshot = mock(QuerySnapshot.class);
        when(snapshot.getDocumentChanges()).thenReturn(List.of(changes));
        return snapshot;
    }

    private static DocumentChange change(DocumentChange.Type type, String groupId, String challengeId, String status) {
        QueryDocumentSnapshot document = mockChallengeDocument(groupId, challengeId);
        when(document.getString("status")).thenReturn(status);
        return mockChange(type, document);
    }

    private static DocumentChange changeWithThrowingStatus(String groupId, String challengeId) {
        QueryDocumentSnapshot document = mockChallengeDocument(groupId, challengeId);
        when(document.getString("status")).thenThrow(new RuntimeException("boom"));
        return mockChange(DocumentChange.Type.MODIFIED, document);
    }

    private static DocumentChange mockChange(DocumentChange.Type type, QueryDocumentSnapshot document) {
        DocumentChange change = mock(DocumentChange.class);
        when(change.getType()).thenReturn(type);
        when(change.getDocument()).thenReturn(document);
        return change;
    }

    private static QueryDocumentSnapshot mockChallengeDocument(String groupId, String challengeId) {
        DocumentReference groupDoc = mock(DocumentReference.class);
        when(groupDoc.getId()).thenReturn(groupId);

        CollectionReference challengesCollection = mock(CollectionReference.class);
        when(challengesCollection.getParent()).thenReturn(groupDoc);

        DocumentReference challengeDoc = mock(DocumentReference.class);
        when(challengeDoc.getParent()).thenReturn(challengesCollection);

        QueryDocumentSnapshot document = mock(QueryDocumentSnapshot.class);
        when(document.getId()).thenReturn(challengeId);
        when(document.getReference()).thenReturn(challengeDoc);
        return document;
    }
}
