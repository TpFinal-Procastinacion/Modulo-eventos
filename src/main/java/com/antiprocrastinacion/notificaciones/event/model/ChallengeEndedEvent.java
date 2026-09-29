package com.antiprocrastinacion.notificaciones.event.model;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class ChallengeEndedEvent {
    private String eventType;
    private String groupId;
    private String challengeId;
    private String timestamp;
}
