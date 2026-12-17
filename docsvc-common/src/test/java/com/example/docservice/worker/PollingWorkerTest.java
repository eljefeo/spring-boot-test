package com.example.docservice.worker;

import com.example.docservice.config.WorkerSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Triggers must coalesce: a burst of on-demand requests causes at most one extra run. */
class PollingWorkerTest {

    private TestWorker worker;

    /** Each run "processes" one item, then reports the queue empty. The first run blocks until released. */
    static class TestWorker extends PollingWorker {
        final AtomicInteger runs = new AtomicInteger();
        final CountDownLatch firstRunStarted = new CountDownLatch(1);
        final CountDownLatch releaseFirstRun = new CountDownLatch(1);
        private boolean itemThisRun;

        TestWorker(PlatformTransactionManager tx) {
            super(WorkerType.FEEDBACK, testSettings(), tx);
        }

        @Override
        protected synchronized boolean processOne() {
            if (!itemThisRun) {
                itemThisRun = true;
                int run = runs.incrementAndGet();
                if (run == 1) {
                    firstRunStarted.countDown();
                    try {
                        releaseFirstRun.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return true;
            }
            itemThisRun = false; // queue empty -> run ends; next run gets a fresh item
            return false;
        }
    }

    /** threads=1, maxAttempts=3, backoff 30s doubling, capped at 5 min. */
    static WorkerSettings testSettings() {
        return new WorkerSettings(true, java.time.Duration.ofMinutes(5), java.time.Duration.ofSeconds(30), 1, 10, 3,
                java.time.Duration.ofSeconds(30), java.time.Duration.ofMinutes(5), java.time.Duration.ofSeconds(60));
    }

    private static PlatformTransactionManager fakeTx() {
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        TransactionStatus status = new SimpleTransactionStatus();
        when(tx.getTransaction(any())).thenReturn(status);
        return tx;
    }

    @AfterEach
    void tearDown() throws Exception {
        if (worker != null) {
            worker.shutdown();
        }
    }

    @Test
    void burstOfTriggersDuringARunCausesExactlyOneMoreRun() throws Exception {
        worker = new TestWorker(fakeTx());

        worker.requestRun("first");
        assertThat(worker.firstRunStarted.await(5, TimeUnit.SECONDS)).isTrue();

        for (int i = 0; i < 50; i++) {      // e.g. 50 uploads while the first run is busy
            worker.requestRun("burst-" + i);
        }
        worker.releaseFirstRun.countDown();

        waitUntilIdle();
        assertThat(worker.runs.get()).isEqualTo(2);
        assertThat(worker.status().lastTrigger()).isEqualTo("burst-49");
    }

    @Test
    void disabledWorkerIgnoresTriggers() throws Exception {
        var disabled = new PollingWorker(WorkerType.LONG_TERM_STORAGE, disabledSettings(), fakeTx()) {
            @Override
            protected boolean processOne() {
                throw new AssertionError("must not run");
            }
        };
        try {
            assertThat(disabled.requestRun("x")).isFalse();
        } finally {
            disabled.shutdown();
        }
    }

    private static WorkerSettings disabledSettings() {
        var w = testSettings();
        return new WorkerSettings(false, w.pollInterval(), w.initialDelay(),
                w.threads(), w.maxItemsPerRun(), w.maxAttempts(), w.initialBackoff(), w.maxBackoff(),
                w.transactionTimeout());
    }

    private void waitUntilIdle() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            WorkerStatus s = worker.status();
            if (!s.running() && !s.queued()) {
                Thread.sleep(100);     // make sure no follow-up run sneaks in
                s = worker.status();
                if (!s.running() && !s.queued()) {
                    return;
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("worker did not become idle");
    }
}
