package de.seschiessl.migrationconsumer.app;

import de.seschiessl.migrationconsumer.apply.Mode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** What the consumer is doing, for {@code GET /status}: the script of the run reads phase, markers, lag and counters from it. */
@Component
public class ConsumerStatus {

    public enum Phase { STARTING, SNAPSHOT, STREAM, FAILED }

    public record Marker(String name, Instant appliedAt, Long markerLagMs) {
    }

    private volatile Phase phase = Phase.STARTING;
    private volatile String mode = "";
    private volatile String error;
    private volatile int consumerLagTx;
    private volatile long consumerLagMs;
    private volatile long markerLagMs = -1;
    private volatile Map<String, Long> snapshotApplied = Map.of();
    private volatile Map<String, Long> snapshotExpected = Map.of();
    private volatile long firstSnapshotRowAt;
    private final AtomicLong transactionsApplied = new AtomicLong();
    private final AtomicLong eventsApplied = new AtomicLong();
    private final AtomicLong skippedBeforeStart = new AtomicLong();
    private final AtomicLong conflictsSkipped = new AtomicLong();
    private final AtomicLong violationsSkipped = new AtomicLong();
    private volatile boolean targetLeadsRequested;
    private final AtomicLong alreadyApplied = new AtomicLong();
    private final List<Marker> markers = new CopyOnWriteArrayList<>();
    private final Map<String, Long> extra = new ConcurrentHashMap<>();

    public void phase(Phase phase) {
        this.phase = phase;
    }

    public void failed(Throwable t) {
        this.error = t.getClass().getSimpleName() + ": " + t.getMessage();
        this.phase = Phase.FAILED;
    }

    public void snapshot(Map<String, Long> applied, Map<String, Long> expected) {
        this.snapshotApplied = applied;
        this.snapshotExpected = expected;
        if (firstSnapshotRowAt == 0 && applied.values().stream().anyMatch(v -> v > 0)) {
            firstSnapshotRowAt = System.currentTimeMillis();
        }
    }

    public void stream(String mode, int lagTx, long oldestCommitMs) {
        this.mode = mode;
        this.consumerLagTx = lagTx;
        this.consumerLagMs = oldestCommitMs == 0 ? 0 : Math.max(0, System.currentTimeMillis() - oldestCommitMs);
    }

    /**
     * @param skipped       events skipped because they violated a constraint or an update had nothing to update
     * @param targetWrites  events skipped because the application has written the row on the target
     * @param mode          the mode the transaction was applied in: before the start marker the skips are the snapshot being ahead, after
     *                      the flip (TARGET_LEADS) they are the two writers meeting
     */
    public void transactionApplied(int events, int skipped, int targetWrites, boolean already, Mode mode) {
        transactionsApplied.incrementAndGet();
        eventsApplied.addAndGet(events);
        if (already) {
            alreadyApplied.incrementAndGet();
        }
        if (mode == Mode.TOLERANT) {
            skippedBeforeStart.addAndGet(skipped);
        } else if (mode == Mode.TARGET_LEADS) {
            violationsSkipped.addAndGet(skipped);
            conflictsSkipped.addAndGet(targetWrites);
        }
    }

    /** The script of a cutover without a write freeze tells the consumer that the target leads from now on (POST /target-leads). */
    public void requestTargetLeads() {
        targetLeadsRequested = true;
    }

    public boolean targetLeadsRequested() {
        return targetLeadsRequested;
    }

    /**
     * A row of migration.marker that has been applied. The heartbeat of Debezium (every 10 s) only gives the running lag from the source to
     * the target; the other markers (start, end) are listed, the script of the run waits for them.
     */
    public void marker(String name, Long lagMs) {
        if (lagMs != null) {
            markerLagMs = lagMs;
        }
        // The heartbeat (every 10 s) and the probe of the script (every second) are not listed: their arrivals are in migration.marker.
        if (!"heartbeat".equals(name) && !"probe".equals(name)) {
            markers.add(new Marker(name, Instant.now(), lagMs));
        }
    }

    public Map<String, Object> view() {
        Map<String, Object> view = new TreeMap<>();
        view.put("phase", phase);
        view.put("mode", mode);
        view.put("error", error);
        view.put("consumer_lag_tx", consumerLagTx);
        view.put("consumer_lag_ms", consumerLagMs);
        view.put("marker_lag_ms", markerLagMs);
        view.put("snapshot_rows_applied", snapshotApplied);
        view.put("snapshot_rows_expected", snapshotExpected);
        view.put("snapshot_started", firstSnapshotRowAt > 0);
        view.put("transactions_applied", transactionsApplied.get());
        view.put("events_applied", eventsApplied.get());
        view.put("skipped_before_start", skippedBeforeStart.get());
        view.put("skipped_conflicts", conflictsSkipped.get());     // rows that the application wrote on the target (TARGET_LEADS)
        view.put("skipped_violations", violationsSkipped.get());   // events that violate a constraint after the flip (TARGET_LEADS)
        view.put("transactions_seen_again", alreadyApplied.get());
        view.put("markers", new ArrayList<>(markers));
        return view;
    }
}
