package com.example.docservice.worker;

import com.example.docservice.common.logging.Actions;
import com.example.docservice.common.logging.LogContext;
import com.example.docservice.common.logging.LogFields;
import com.example.docservice.config.WorkerSettings;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Base for the table-driven background workers (feedback, long-term storage).
 *
 * <h2>When it runs</h2>
 * <ul>
 *   <li><b>Scheduled</b>: every {@code poll-interval} (default 5 minutes) - subclasses put
 *       {@code @Scheduled} on a method that calls {@link #requestRun(String)}.</li>
 *   <li><b>On demand</b>: whenever new work is committed ({@link WorkRequestedEvent}, after commit),
 *       or through the ops endpoint {@code POST /ops/v1/workers/{type}/run}.</li>
 * </ul>
 *
 * <h2>Coalescing</h2>
 * Requests never pile up. If a run is in progress when a trigger arrives, exactly one more run follows
 * it; 100 uploads in one second cause at most two runs, not 100. Runs are executed on a dedicated
 * coordinator thread, so triggering never blocks the HTTP request that caused it.
 *
 * <h2>Two servers</h2>
 * A trigger wakes only the worker on the server where it happened. That is enough: one run drains
 * every due row, and SKIP LOCKED keeps it from colliding with the other server's run.
 *
 * <h2>Per item</h2>
 * Two styles, chosen by {@link #itemInTransaction()}:
 * <ul>
 *   <li><b>Lock for the whole item</b> (default; callback, long-term storage): each worker thread loops: one
 *       REQUIRES_NEW transaction -> {@link #processOne()} (claim one row with FOR UPDATE SKIP LOCKED, do
 *       the external call, update the row) -> commit. Right for short calls.</li>
 *   <li><b>Claim, then work</b> (merge): {@link #processOne()} runs with no surrounding transaction.
 *       It claims the row in its own short transaction (SKIP LOCKED, set PROCESSING + lease), commits,
 *       does the long work, then records the result in another short transaction. Right for work that
 *       takes minutes, so no row lock or DB connection is held that long.</li>
 * </ul>
 */
public abstract class PollingWorker {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    private final WorkerType type;
    private final WorkerSettings settings;
    private final TransactionTemplate tx;
    private final ExecutorService pool;
    private final ExecutorService coordinator;
    protected final String node;

    /** A run is queued or executing on the coordinator. */
    private final AtomicBoolean queued = new AtomicBoolean();
    /** Someone asked for a run since the current one started. */
    private final AtomicBoolean rerunRequested = new AtomicBoolean();
    private volatile boolean shuttingDown;

    private volatile String lastTrigger;
    private volatile Instant lastRunStarted;
    private volatile Instant lastRunFinished;
    private volatile int lastRunProcessed;
    private volatile boolean running;
    private final AtomicLong totalProcessed = new AtomicLong();

    protected PollingWorker(WorkerType type, WorkerSettings settings, PlatformTransactionManager txManager) {
        this.type = type;
        this.settings = settings;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tx.setTimeout((int) settings.transactionTimeout().toSeconds());
        this.node = hostName();

        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newFixedThreadPool(settings.threads(), r -> daemon(r, type.id() + "-worker-" + n.incrementAndGet()));
        this.coordinator = Executors.newSingleThreadExecutor(r -> daemon(r, type.id() + "-coordinator"));
    }

    /**
     * Claim one due row, process it, update it. Return false when there was nothing to claim.
     * Runs inside its own transaction unless {@link #itemInTransaction()} returns false.
     */
    protected abstract boolean processOne();

    /** false = processOne() manages its own short transactions (claim-then-work style). */
    protected boolean itemInTransaction() {
        return true;
    }

    public WorkerType type() {
        return type;
    }

    protected WorkerSettings settings() {
        return settings;
    }

    /** Non-blocking. Safe to call from any thread, any number of times. */
    public boolean requestRun(String trigger) {
        if (!settings.enabled() || shuttingDown) {
            log.debug("{} worker disabled, ignoring trigger {}", type.id(), trigger);
            return false;
        }
        lastTrigger = trigger;
        rerunRequested.set(true);
        if (queued.compareAndSet(false, true)) {
            coordinator.execute(this::runLoop);
        }
        return true;
    }

    /** On-demand trigger after the inserting transaction commits (or immediately if there was none). */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWorkRequested(WorkRequestedEvent event) {
        if (event.type() != type) {
            return;
        }
        boolean accepted = requestRun("on-demand:" + event.reason());
        Actions.info(log, Actions.WORKER_TRIGGER, accepted ? "success" : "skipped",
                "Worker trigger after commit", LogFields.WORKER, type.id(), LogFields.TRIGGER, event.reason());
    }

    private void runLoop() {
        try {
            while (!shuttingDown && rerunRequested.getAndSet(false)) {
                runOnce(lastTrigger);
            }
        } catch (Throwable t) {
            log.error("{} worker run loop failed", type.id(), t);
        } finally {
            queued.set(false);
            // A trigger may have arrived between the last check and queued=false; don't lose it.
            if (!shuttingDown && rerunRequested.get() && queued.compareAndSet(false, true)) {
                coordinator.execute(this::runLoop);
            }
        }
    }

    private void runOnce(String trigger) {
        String runId = UUID.randomUUID().toString().substring(0, 8);
        running = true;
        lastRunStarted = Instant.now();
        long start = System.nanoTime();
        int total = 0;
        try (LogContext ignored = LogContext.of(LogFields.WORKER, type.id(), LogFields.RUN_ID, runId,
                LogFields.TRIGGER, trigger)) {
            log.debug("{} run {} started (trigger={})", type.id(), runId, trigger);

            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < settings.threads(); i++) {
                futures.add(pool.submit(() -> {
                    try (LogContext t = LogContext.of(LogFields.WORKER, type.id(), LogFields.RUN_ID, runId,
                            LogFields.TRIGGER, trigger)) {
                        return drain();
                    }
                }));
            }
            for (Future<Integer> f : futures) {
                try {
                    total += f.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    log.error("{} worker thread failed", type.id(), e);
                }
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            Actions.info(log, Actions.WORKER_RUN, "success", "Worker run finished",
                    "processed", total, LogFields.DURATION_MS, ms, "node", node);
        } finally {
            lastRunProcessed = total;
            totalProcessed.addAndGet(total);
            lastRunFinished = Instant.now();
            running = false;
        }
    }

    private int drain() {
        int processed = 0;
        while (!shuttingDown && processed < settings.maxItemsPerRun()) {
            Boolean didWork;
            try {
                didWork = itemInTransaction() ? tx.execute(status -> processOne()) : processOne();
            } catch (Exception e) {
                // DB trouble (lost connection, tx timeout...). The row is still claimable (rolled back,
                // or its lease will expire) and will be picked up by a later run.
                Actions.error(log, Actions.WORKER_RUN, "failure", "Worker item failed; row left for a later run", e);
                return processed;
            }
            if (!Boolean.TRUE.equals(didWork)) {
                break; // nothing due that isn't already locked by someone else
            }
            processed++;
        }
        return processed;
    }

    public WorkerStatus status() {
        return new WorkerStatus(type.id(), node, settings.enabled(), running, queued.get(), lastTrigger,
                lastRunStarted, lastRunFinished, lastRunProcessed, totalProcessed.get(),
                settings.pollInterval().toString());
    }

    @PreDestroy
    public void shutdown() throws InterruptedException {
        shuttingDown = true;
        coordinator.shutdown();
        pool.shutdown();
        if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
            pool.shutdownNow();
        }
        coordinator.awaitTermination(5, TimeUnit.SECONDS);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
