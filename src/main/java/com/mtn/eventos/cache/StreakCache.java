package com.mtn.eventos.cache;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

@Component
public class StreakCache {

    private final ConcurrentHashMap<String, Integer> streaks = new ConcurrentHashMap<>();

    public Integer get(String userId) {
        return streaks.get(userId);
    }

    public void put(String userId, int streakDays) {
        streaks.put(userId, streakDays);
    }

    public void remove(String userId) {
        streaks.remove(userId);
    }
}
