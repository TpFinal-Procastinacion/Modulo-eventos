package com.mtn.eventos.event;

import lombok.Value;

@Value
public class StreakMilestoneEvent {
    String eventType = "streak_milestone";
    String userId;
    int streakDays;
    String timestamp;
}
