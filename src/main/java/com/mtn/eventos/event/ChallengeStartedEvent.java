package com.mtn.eventos.event;

import lombok.Value;

@Value
public class ChallengeStartedEvent {
    String eventType = "challenge_started";
    String groupId;
    String challengeId;
    String timestamp;
}
