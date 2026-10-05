package com.mtn.eventos.cache;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class GroupRankingCache {

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, Integer>> groups = new ConcurrentHashMap<>();

    public Map<String, Integer> snapshot(String groupId) {
        ConcurrentHashMap<String, Integer> inner = groups.get(groupId);
        return inner == null ? Collections.emptyMap() : Map.copyOf(inner);
    }

    public void put(String groupId, String userId, int rank) {
        groups.computeIfAbsent(groupId, key -> new ConcurrentHashMap<>()).put(userId, rank);
    }

    public void remove(String groupId, String userId) {
        groups.computeIfPresent(groupId, (key, inner) -> {
            inner.remove(userId);
            return inner.isEmpty() ? null : inner;
        });
    }

    int groupCount() {
        return groups.size();
    }
}
