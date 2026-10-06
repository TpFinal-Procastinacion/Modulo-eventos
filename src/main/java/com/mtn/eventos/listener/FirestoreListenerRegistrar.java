package com.mtn.eventos.listener;

import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.ListenerRegistration;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class FirestoreListenerRegistrar {

    private final Firestore firestore;
    private final RankingChangedListener rankingChangedListener;
    private final ChallengeEndedListener challengeEndedListener;
    private final StreakBrokenListener streakBrokenListener;
    private final ChallengeStartedListener challengeStartedListener;
    private final MemberJoinedListener memberJoinedListener;
    private final StreakMilestoneListener streakMilestoneListener;

    private List<ListenerRegistration> registrations = List.of();

    @EventListener(ApplicationReadyEvent.class)
    void onApplicationReady() {
        registrations = List.of(
                rankingChangedListener.register(firestore),
                challengeEndedListener.register(firestore),
                streakBrokenListener.register(firestore),
                challengeStartedListener.register(firestore),
                memberJoinedListener.register(firestore),
                streakMilestoneListener.register(firestore));
        log.info("Listeners de Firestore registrados: count={}", registrations.size());
    }

    @PreDestroy
    void onShutdown() {
        for (ListenerRegistration registration : registrations) {
            try {
                registration.remove();
            } catch (RuntimeException ex) {
                log.warn("Error dando de baja un listener: exceptionType={}, exceptionMessage={}",
                        ex.getClass().getSimpleName(), ex.getMessage());
            }
        }
        log.info("Listeners de Firestore dados de baja: count={}", registrations.size());
    }
}
