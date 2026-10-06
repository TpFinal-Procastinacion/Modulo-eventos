package com.mtn.eventos.listener;

import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.ListenerRegistration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FirestoreListenerRegistrarTest {

    private Firestore firestore;
    private RankingChangedListener rankingChangedListener;
    private ChallengeEndedListener challengeEndedListener;
    private StreakBrokenListener streakBrokenListener;
    private ChallengeStartedListener challengeStartedListener;
    private MemberJoinedListener memberJoinedListener;
    private StreakMilestoneListener streakMilestoneListener;
    private FirestoreListenerRegistrar registrar;

    private ListenerRegistration rankingRegistration;
    private ListenerRegistration challengeRegistration;
    private ListenerRegistration streakRegistration;

    @BeforeEach
    void setUp() {
        firestore = mock(Firestore.class);
        rankingChangedListener = mock(RankingChangedListener.class);
        challengeEndedListener = mock(ChallengeEndedListener.class);
        streakBrokenListener = mock(StreakBrokenListener.class);
        challengeStartedListener = mock(ChallengeStartedListener.class);
        memberJoinedListener = mock(MemberJoinedListener.class);
        streakMilestoneListener = mock(StreakMilestoneListener.class);
        when(challengeStartedListener.register(firestore)).thenReturn(mock(ListenerRegistration.class));
        when(memberJoinedListener.register(firestore)).thenReturn(mock(ListenerRegistration.class));
        when(streakMilestoneListener.register(firestore)).thenReturn(mock(ListenerRegistration.class));

        rankingRegistration = mock(ListenerRegistration.class);
        challengeRegistration = mock(ListenerRegistration.class);
        streakRegistration = mock(ListenerRegistration.class);
        when(rankingChangedListener.register(firestore)).thenReturn(rankingRegistration);
        when(challengeEndedListener.register(firestore)).thenReturn(challengeRegistration);
        when(streakBrokenListener.register(firestore)).thenReturn(streakRegistration);

        registrar = new FirestoreListenerRegistrar(
                firestore, rankingChangedListener, challengeEndedListener, streakBrokenListener,
                challengeStartedListener, memberJoinedListener, streakMilestoneListener);
    }

    @Test
    void applicationReadyRegistersAllListenersExactlyOnce() {
        registrar.onApplicationReady();

        verify(rankingChangedListener, times(1)).register(any());
        verify(challengeEndedListener, times(1)).register(any());
        verify(streakBrokenListener, times(1)).register(any());
        verify(challengeStartedListener, times(1)).register(any());
        verify(memberJoinedListener, times(1)).register(any());
        verify(streakMilestoneListener, times(1)).register(any());
    }

    @Test
    void preDestroyRemovesAllThreeRegistrationsExactlyOnce() {
        registrar.onApplicationReady();

        registrar.onShutdown();

        verify(rankingRegistration, times(1)).remove();
        verify(challengeRegistration, times(1)).remove();
        verify(streakRegistration, times(1)).remove();
    }

    @Test
    void preDestroyIsolatesFailureOfOneRemovalFromTheOthers() {
        doThrow(new RuntimeException("boom")).when(rankingRegistration).remove();
        registrar.onApplicationReady();

        assertDoesNotThrow(() -> registrar.onShutdown());

        verify(rankingRegistration, times(1)).remove();
        verify(challengeRegistration, times(1)).remove();
        verify(streakRegistration, times(1)).remove();
    }

    @Test
    void preDestroyBeforeApplicationReadyDoesNotThrow() {
        assertDoesNotThrow(() -> registrar.onShutdown());
    }
}
