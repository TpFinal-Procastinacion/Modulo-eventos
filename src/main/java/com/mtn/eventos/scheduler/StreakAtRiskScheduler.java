package com.mtn.eventos.scheduler;

import com.google.cloud.Timestamp;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.mtn.eventos.event.StreakAtRiskEvent;
import com.mtn.eventos.publisher.EventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * streak_at_risk no nace de un cambio en Firestore sino del reloj: a partir de cierta hora,
 * un usuario con racha (streakDays > 0) cuyo lastUsageAt no es de hoy esta por perderla.
 * Se avisa como maximo una vez por usuario por dia.
 *
 * Desactivado por defecto (STREAK_AT_RISK_ENABLED=true para activarlo).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "eventos.streak-at-risk.enabled", havingValue = "true")
public class StreakAtRiskScheduler {

    private final Firestore firestore;
    private final EventPublisher eventPublisher;
    private final Clock clock;
    private final ZoneId zone;
    private final int alertHour;

    private final Set<String> notifiedToday = ConcurrentHashMap.newKeySet();
    private volatile LocalDate notifiedDate;

    @Autowired
    public StreakAtRiskScheduler(Firestore firestore,
                                 EventPublisher eventPublisher,
                                 @Value("${eventos.streak-at-risk.zone}") String zone,
                                 @Value("${eventos.streak-at-risk.hour}") int alertHour) {
        this(firestore, eventPublisher, Clock.systemUTC(), ZoneId.of(zone), alertHour);
    }

    StreakAtRiskScheduler(Firestore firestore, EventPublisher eventPublisher,
                          Clock clock, ZoneId zone, int alertHour) {
        this.firestore = firestore;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.zone = zone;
        this.alertHour = alertHour;
    }

    @Scheduled(fixedDelayString = "${eventos.streak-at-risk.interval-ms}",
               initialDelayString = "${eventos.streak-at-risk.interval-ms}")
    public void check() {
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(zone);
        if (now.getHour() < alertHour) {
            return;
        }
        try {
            List<? extends DocumentSnapshot> users = firestore.collection("users")
                    .whereGreaterThan("streakDays", 0)
                    .get().get()
                    .getDocuments();
            processUsers(users, now);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.error("Fallo la revision de rachas en riesgo: exceptionType={}, exceptionMessage={}",
                    ex.getClass().getSimpleName(), ex.getMessage());
        }
    }

    void processUsers(List<? extends DocumentSnapshot> users, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        if (!today.equals(notifiedDate)) {
            notifiedToday.clear();
            notifiedDate = today;
        }

        for (DocumentSnapshot user : users) {
            Long streakDays = user.getLong("streakDays");
            Timestamp lastUsage = user.getTimestamp("lastUsageAt");
            if (lastUsage == null) {
                lastUsage = user.getTimestamp("lastSync"); // el esquema actual de users usa lastSync
            }
            if (streakDays == null || streakDays <= 0 || usedOn(lastUsage, today)) {
                continue;
            }
            String userId = user.getId();
            if (!notifiedToday.add(userId)) {
                continue;
            }
            log.info("Racha en riesgo detectada: userId={}, streakDays={}", userId, streakDays);
            eventPublisher.publishStreakAtRisk(new StreakAtRiskEvent(
                    userId, streakDays.intValue(), DateTimeFormatter.ISO_INSTANT.format(Instant.now(clock))));
        }
    }

    private boolean usedOn(Timestamp lastUsageAt, LocalDate day) {
        return lastUsageAt != null
                && lastUsageAt.toDate().toInstant().atZone(zone).toLocalDate().equals(day);
    }
}
