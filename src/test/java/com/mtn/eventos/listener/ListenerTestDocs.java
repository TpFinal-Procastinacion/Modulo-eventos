package com.mtn.eventos.listener;

import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.QueryDocumentSnapshot;
import com.google.cloud.firestore.QuerySnapshot;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Helpers para armar snapshots de Firestore falsos en los tests de los listeners nuevos. */
final class ListenerTestDocs {

    private ListenerTestDocs() {
    }

    static QuerySnapshot snapshotOf(DocumentChange... changes) {
        QuerySnapshot snapshot = mock(QuerySnapshot.class);
        when(snapshot.getDocumentChanges()).thenReturn(List.of(changes));
        return snapshot;
    }

    static DocumentChange change(DocumentChange.Type type, QueryDocumentSnapshot document) {
        DocumentChange change = mock(DocumentChange.class);
        when(change.getType()).thenReturn(type);
        when(change.getDocument()).thenReturn(document);
        return change;
    }

    /** Documento en /groups/{groupId}/{subcollection}/{docId}. */
    static QueryDocumentSnapshot subDocument(String groupId, String docId) {
        DocumentReference groupDoc = mock(DocumentReference.class);
        when(groupDoc.getId()).thenReturn(groupId);
        CollectionReference subCollection = mock(CollectionReference.class);
        when(subCollection.getParent()).thenReturn(groupDoc);
        DocumentReference docRef = mock(DocumentReference.class);
        when(docRef.getParent()).thenReturn(subCollection);

        QueryDocumentSnapshot document = mock(QueryDocumentSnapshot.class);
        when(document.getId()).thenReturn(docId);
        when(document.getReference()).thenReturn(docRef);
        return document;
    }

    static DocumentChange challenge(DocumentChange.Type type, String groupId, String challengeId, String status) {
        QueryDocumentSnapshot document = subDocument(groupId, challengeId);
        when(document.getString("status")).thenReturn(status);
        return change(type, document);
    }

    static DocumentChange member(DocumentChange.Type type, String groupId, String userId) {
        return change(type, subDocument(groupId, userId));
    }

    static DocumentChange user(DocumentChange.Type type, String userId, Long streakDays) {
        QueryDocumentSnapshot document = mock(QueryDocumentSnapshot.class);
        when(document.getId()).thenReturn(userId);
        when(document.getLong("streakDays")).thenReturn(streakDays);
        return change(type, document);
    }
}
