package com.antiprocrastinacion.notificaciones.event.model;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class StreakBrokenEvent {
    private String eventType;
    private String userId;
    private String groupId;
    private String timestamp;
}
