package com.mtn.eventos.cache;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

@Component
public class ChallengeStatusCache {

    private final ConcurrentHashMap<String, String> statuses = new ConcurrentHashMap<>();

    public static String keyOf(String groupId, String challengeId) {
        return groupId + "/" + challengeId;
    }

    public String get(String challengeKey) {
        return statuses.get(challengeKey);
    }

    public void put(String challengeKey, String status) {
        statuses.put(challengeKey, status);
    }

    public void remove(String challengeKey) {
        statuses.remove(challengeKey);
    }
}
