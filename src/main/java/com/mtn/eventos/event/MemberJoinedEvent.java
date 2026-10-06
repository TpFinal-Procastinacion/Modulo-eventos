package com.mtn.eventos.event;

import lombok.Value;

@Value
public class MemberJoinedEvent {
    String eventType = "member_joined";
    String groupId;
    String userId;
    String timestamp;
}
