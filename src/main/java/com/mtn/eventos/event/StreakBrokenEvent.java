package com.mtn.eventos.event;

import lombok.Value;

@Value
public class StreakBrokenEvent {
    String eventType = "streak_broken";
    String userId;
    String groupId;
    String timestamp;
}
