package com.antiprocrastinacion.notificaciones.event.model;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
public class RankingChangedEvent {
    private String eventType;
    private String groupId;
    private List<RankEntry> previousRanking;
    private List<RankEntry> newRanking;
    private String timestamp;
}
