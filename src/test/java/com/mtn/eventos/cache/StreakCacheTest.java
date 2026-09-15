package com.mtn.eventos.cache;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StreakCacheTest {

    @Test
    void getOnAnUnknownUserReturnsNullWithoutThrowing() {
        StreakCache cache = new StreakCache();

        assertThat(cache.get("u1")).isNull();
    }

    @Test
    void putThenGetReturnsTheStoredStreak() {
        StreakCache cache = new StreakCache();

        cache.put("u1", 5);

        assertThat(cache.get("u1")).isEqualTo(5);
    }

    @Test
    void removeThenGetReturnsNullAgain() {
        StreakCache cache = new StreakCache();
        cache.put("u1", 5);

        cache.remove("u1");

        assertThat(cache.get("u1")).isNull();
    }
}
