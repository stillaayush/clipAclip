package com.clipaclip.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class JobExecutorTest {
    @Test
    void configuredExecutorRunsOneJobAtATimeInFifoOrder() throws Exception {
        ThreadPoolTaskExecutor executor = (ThreadPoolTaskExecutor)
                new ClipAclipApiApplication().jobExecutor(1, 3);
        executor.initialize();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch allFinished = new CountDownLatch(3);
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());

        try {
            executor.execute(() -> {
                order.add(1);
                firstStarted.countDown();
                try {
                    releaseFirst.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } finally {
                    allFinished.countDown();
                }
            });
            assertTrue(firstStarted.await(1, TimeUnit.SECONDS));
            executor.execute(() -> {
                order.add(2);
                allFinished.countDown();
            });
            executor.execute(() -> {
                order.add(3);
                allFinished.countDown();
            });
            assertEquals(1, order.size());
            releaseFirst.countDown();
            assertTrue(allFinished.await(2, TimeUnit.SECONDS));
            assertEquals(List.of(1, 2, 3), order);
        } finally {
            releaseFirst.countDown();
            executor.shutdown();
        }
    }
}
