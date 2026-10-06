package com.mtn.eventos.event;

import lombok.Value;

@Value
public class StreakAtRiskEvent {
    String eventType = "streak_at_risk";
    String userId;
    int streakDays;
    String timestamp;
}
