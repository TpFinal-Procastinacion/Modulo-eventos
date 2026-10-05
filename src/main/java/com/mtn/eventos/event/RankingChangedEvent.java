package com.mtn.eventos.event;

import lombok.Value;

import java.util.List;

@Value
public class RankingChangedEvent {
    String eventType = "ranking_changed";
    String groupId;
    List<RankingEntry> previousRanking;
    List<RankingEntry> newRanking;
    String timestamp;
}
