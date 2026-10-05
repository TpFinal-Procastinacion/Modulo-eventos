package com.mtn.eventos.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

class GroupRankingCacheTest {

    @Test
    void snapshotOnFreshCacheIsEmptyNotNull() {
        GroupRankingCache cache = new GroupRankingCache();

        assertThat(cache.snapshot("g1")).isNotNull().isEmpty();
    }

    @Test
    void snapshotReflectsThePutValue() {
        GroupRankingCache cache = new GroupRankingCache();

        cache.put("g1", "u1", 3);

        assertThat(cache.snapshot("g1")).containsExactly(entry("u1", 3));
    }

    @Test
    void snapshotIsAnImmutableCopy() {
        GroupRankingCache cache = new GroupRankingCache();
        cache.put("g1", "u1", 3);

        Map<String, Integer> snapshot = cache.snapshot("g1");

        assertThatThrownBy(() -> snapshot.put("u2", 5))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void snapshotTakenBeforeALaterPutDoesNotChangeRetroactively() {
        GroupRankingCache cache = new GroupRankingCache();
        cache.put("g1", "u1", 3);

        Map<String, Integer> before = cache.snapshot("g1");
        cache.put("g1", "u1", 5);
        cache.put("g1", "u2", 1);

        assertThat(before).containsExactly(entry("u1", 3));
        assertThat(cache.snapshot("g1")).hasSize(2).containsEntry("u1", 5).containsEntry("u2", 1);
    }

    @Test
    void putThenRemoveResultsInAnEmptySnapshotAgain() {
        GroupRankingCache cache = new GroupRankingCache();
        cache.put("g1", "u1", 3);

        cache.remove("g1", "u1");

        assertThat(cache.snapshot("g1")).isEmpty();
    }

    @Test
    void removingTheLastMemberPrunesTheEmptyInnerGroupMap() {
        GroupRankingCache cache = new GroupRankingCache();
        assertThat(cache.groupCount()).isZero();

        cache.put("g1", "u1", 3);
        assertThat(cache.groupCount()).isEqualTo(1);

        cache.remove("g1", "u1");

        assertThat(cache.groupCount()).isZero();
    }

    @Test
    @Timeout(10)
    void concurrentPutsForTheSameGroupDoNotLoseAnyEntry() throws InterruptedException {
        GroupRankingCache cache = new GroupRankingCache();
        int threadCount = 200;
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threadCount);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            int userIndex = i;
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    cache.put("g1", "u" + userIndex, userIndex);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        done.await();
        pool.shutdown();

        assertThat(cache.snapshot("g1")).hasSize(threadCount);
    }
}
