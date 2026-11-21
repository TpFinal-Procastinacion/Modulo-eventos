package com.mtn.eventos.listener;

import com.google.api.core.ApiFutures;
import com.google.cloud.firestore.DocumentChange;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.QueryDocumentSnapshot;
import com.mtn.eventos.event.MemberJoinedEvent;
import com.mtn.eventos.publisher.EventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static com.mtn.eventos.listener.ListenerTestDocs.change;
import static com.mtn.eventos.listener.ListenerTestDocs.member;
import static com.mtn.eventos.listener.ListenerTestDocs.snapshotOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MemberJoinedListenerTest {

    private EventPublisher eventPublisher;
    private MemberJoinedListener listener;

    @BeforeEach
    void setUp() {
        eventPublisher = mock(EventPublisher.class);
        listener = new MemberJoinedListener(eventPublisher);
    }

    @Test
    void initialSnapshotDoesNotPublish() {
        listener.onEvent(snapshotOf(member(DocumentChange.Type.ADDED, "g1", "u1")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void memberAddedAfterInitialSnapshotPublishes() {
        listener.onEvent(snapshotOf(), null);

        DocumentChange addition = member(DocumentChange.Type.ADDED, "g1", "u2");
        DocumentReference parent = addition.getDocument().getReference().getParent().getParent();
        DocumentSnapshot legacyGroup = mock(DocumentSnapshot.class);
        when(parent.get()).thenReturn(ApiFutures.immediateFuture(legacyGroup));
        listener.onEvent(snapshotOf(addition), null);

        ArgumentCaptor<MemberJoinedEvent> captor = ArgumentCaptor.forClass(MemberJoinedEvent.class);
        verify(eventPublisher).publishMemberJoined(captor.capture());
        assertThat(captor.getValue().getGroupId()).isEqualTo("g1");
        assertThat(captor.getValue().getUserId()).isEqualTo("u2");
    }

    @Test
    void modifiedAndRemovedMembersDoNotPublish() {
        listener.onEvent(snapshotOf(), null);

        listener.onEvent(snapshotOf(
                member(DocumentChange.Type.MODIFIED, "g1", "u1"),
                member(DocumentChange.Type.REMOVED, "g1", "u2")), null);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void publishesOnlyTheNewParticipant() {
        listener.onGroups(snapshotOf(group(DocumentChange.Type.ADDED, "u1")), null);
        listener.onGroups(snapshotOf(group(DocumentChange.Type.MODIFIED, "u1", "u2")), null);
        listener.onGroups(snapshotOf(group(DocumentChange.Type.MODIFIED, "u2", "u1")), null);
        listener.onGroups(snapshotOf(group(DocumentChange.Type.MODIFIED, "u1")), null);

        ArgumentCaptor<MemberJoinedEvent> captor = ArgumentCaptor.forClass(MemberJoinedEvent.class);
        verify(eventPublisher).publishMemberJoined(captor.capture());
        assertThat(captor.getValue().getGroupId()).isEqualTo("g1");
        assertThat(captor.getValue().getUserId()).isEqualTo("u2");
    }

    @Test
    void groupCreationDoesNotNotifyTheCreator() {
        listener.onGroups(snapshotOf(), null);
        listener.onGroups(snapshotOf(group(DocumentChange.Type.ADDED, "u1")), null);

        verifyNoInteractions(eventPublisher);
    }

    private DocumentChange group(DocumentChange.Type type, String... userIds) {
        QueryDocumentSnapshot group = mock(QueryDocumentSnapshot.class);
        when(group.getId()).thenReturn("g1");
        when(group.getString("creatorUid")).thenReturn("u1");
        List<DocumentReference> participants = List.of(userIds).stream().map(userId -> {
            DocumentReference user = mock(DocumentReference.class);
            when(user.getId()).thenReturn(userId);
            return user;
        }).toList();
        when(group.get("participants")).thenReturn(participants);
        return change(type, group);
    }
}
