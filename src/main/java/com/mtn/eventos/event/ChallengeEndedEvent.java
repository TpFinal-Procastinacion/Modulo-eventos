package com.mtn.eventos.event;

import lombok.Value;

@Value
public class ChallengeEndedEvent {
    String eventType = "challenge_ended";
    String groupId;
    String challengeId;
    String timestamp;
}
