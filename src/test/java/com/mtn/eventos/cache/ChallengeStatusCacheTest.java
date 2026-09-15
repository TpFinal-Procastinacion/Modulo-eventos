package com.mtn.eventos.cache;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChallengeStatusCacheTest {

    @Test
    void keyOfCombinesGroupIdAndChallengeId() {
        assertThat(ChallengeStatusCache.keyOf("g1", "c1")).isEqualTo("g1/c1");
    }

    @Test
    void getOnAnUnknownKeyReturnsNullWithoutThrowing() {
        ChallengeStatusCache cache = new ChallengeStatusCache();

        assertThat(cache.get("g1/c1")).isNull();
    }

    @Test
    void putThenGetReturnsTheStoredStatus() {
        ChallengeStatusCache cache = new ChallengeStatusCache();

        cache.put("g1/c1", "active");

        assertThat(cache.get("g1/c1")).isEqualTo("active");
    }

    @Test
    void removeThenGetReturnsNullAgain() {
        ChallengeStatusCache cache = new ChallengeStatusCache();
        cache.put("g1/c1", "active");

        cache.remove("g1/c1");

        assertThat(cache.get("g1/c1")).isNull();
    }
}
