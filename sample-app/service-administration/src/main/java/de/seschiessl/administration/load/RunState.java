package de.seschiessl.administration.load;

import de.seschiessl.administration.api.model.LoadRun;
import de.seschiessl.administration.api.model.LoadRunRequest;
import de.seschiessl.administration.api.model.RunEvent;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/** Everything that belongs to one load run: the state, the counters, the files and the writes that were acknowledged. */
final class RunState {

    /** The fate of a write. */
    enum WriteState {
        /** The service answered 201: the message has to be in the database that is verified. */
        ACKNOWLEDGED,
        /** It was deleted by the run itself (acknowledged): expected not to be there. */
        DELETED,
        /** No answer (timeout, connection lost, server error): it may or may not have happened. */
        UNKNOWN
    }

    /** A message that the run created (or tried to). */
    static final class Written {
        final long userId;
        final String clientRef;
        final String hash;
        volatile Long messageId;
        volatile WriteState state;

        Written(long userId, String clientRef, String hash, Long messageId, WriteState state) {
            this.userId = userId;
            this.clientRef = clientRef;
            this.hash = hash;
            this.messageId = messageId;
            this.state = state;
        }
    }

    final UUID id = UUID.randomUUID();
    final LoadRunRequest request;
    final Scenario scenario;
    final Path directory;
    final AtomicBoolean stop = new AtomicBoolean();

    volatile LoadRun.StatusEnum status = LoadRun.StatusEnum.QUEUED;
    volatile OffsetDateTime startedAt;
    volatile OffsetDateTime finishedAt;
    volatile String error;

    final Histogram readLatency = new Histogram();
    final Histogram writeLatency = new Histogram();
    final LongAdder readFailed = new LongAdder();
    final LongAdder writeFailed = new LongAdder();
    final Map<String, LongAdder> errorsByCode = new ConcurrentHashMap<>();
    final Map<String, LongAdder> requestsByDatabase = new ConcurrentHashMap<>();

    final List<RunEvent> events = new CopyOnWriteArrayList<>();
    final ConcurrentLinkedQueue<String> requestLines = new ConcurrentLinkedQueue<>();
    final Map<String, Written> writes = new ConcurrentHashMap<>();

    /** Messages that were seen in answers (user id, message id) to read; filled by the list operations. */
    final long[][] known = new long[20_000][];
    final LongAdder knownCount = new LongAdder();
    /**
     * Messages that this run deleted itself. A list shows the newest messages first, which are the ones that this run
     * has just created, so they get into {@link #known}; a read of one of them after its delete would be a 404 that
     * the run caused itself and that has nothing to do with the system under test.
     */
    final Set<Long> deleted = ConcurrentHashMap.newKeySet();
    /** Acknowledged creates of this run that can still be changed or deleted. */
    final List<Written> alive = new ArrayList<>();

    RunState(LoadRunRequest request, Scenario scenario, Path runsDirectory) {
        this.request = request;
        this.scenario = scenario;
        this.directory = runsDirectory.resolve(id.toString());
    }

    void learn(long userId, long messageId) {
        if (deleted.contains(messageId)) {
            return;
        }
        long index = knownCount.sum();
        knownCount.increment();
        known[(int) (index % known.length)] = new long[] {userId, messageId};
    }

    /** A message to read that this run has not deleted, or null if there is none (a few tries, then the caller lists). */
    long[] pickKnown(long random) {
        long filled = Math.min(knownCount.sum(), known.length);
        if (filled == 0) {
            return null;
        }
        long next = random;
        for (int attempt = 0; attempt < 8; attempt++) {
            long[] candidate = known[(int) Math.floorMod(next, filled)];
            if (candidate != null && !deleted.contains(candidate[1])) {
                return candidate;
            }
            // Another position, deterministic from the random number.
            next = next * 6364136223846793005L + 1442695040888963407L;
        }
        return null;
    }

    void markDeleted(long messageId) {
        deleted.add(messageId);
    }

    synchronized void addAlive(Written written) {
        alive.add(written);
    }

    /** Takes one of the live messages out of the pool (to delete it), or null. */
    synchronized Written takeAlive(long random) {
        if (alive.isEmpty()) {
            return null;
        }
        int index = (int) Math.floorMod(random, (long) alive.size());
        Written chosen = alive.get(index);
        alive.set(index, alive.get(alive.size() - 1));
        alive.remove(alive.size() - 1);
        return chosen;
    }

    /** One of the live messages, which stays in the pool, or null. */
    synchronized Written peekAlive(long random) {
        return alive.isEmpty() ? null : alive.get((int) Math.floorMod(random, (long) alive.size()));
    }

    boolean active() {
        return status == LoadRun.StatusEnum.QUEUED || status == LoadRun.StatusEnum.WARMING_UP
                || status == LoadRun.StatusEnum.RUNNING || status == LoadRun.StatusEnum.STOPPING;
    }
}
