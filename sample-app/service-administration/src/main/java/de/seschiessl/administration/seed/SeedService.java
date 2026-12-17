package de.seschiessl.administration.seed;

import de.seschiessl.administration.api.model.SeedRequest;
import de.seschiessl.administration.api.model.SeedRun;
import de.seschiessl.administration.config.AdministrationProperties;
import de.seschiessl.administration.db.Databases;
import de.seschiessl.administration.db.Databases.Handle;
import de.seschiessl.administration.db.Errors.ConflictException;
import de.seschiessl.administration.db.Errors.NotFoundException;
import de.seschiessl.administration.run.Busy;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Fills an empty database with generated data, in the background; a run can be watched and cancelled. */
@Service
public class SeedService {

    private static final Logger log = LoggerFactory.getLogger(SeedService.class);
    /** About this many messages per block (a block is one transaction on one connection). */
    private static final long BLOCK_MESSAGES = 40_000;
    private static final int BLOCK_USERS_MAX = 4_000;

    private final Databases databases;
    private final Busy busy;
    private final int workers;
    private final ExecutorService controller = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<UUID, Run> runs = new ConcurrentHashMap<>();

    public SeedService(Databases databases, Busy busy, AdministrationProperties properties) {
        this.databases = databases;
        this.busy = busy;
        this.workers = Math.max(1, properties.seedWorkers());
    }

    /** The state of one run, written by the threads of the run and read by the API. */
    private static final class Run {
        final UUID id = UUID.randomUUID();
        final SeedRequest request;
        final Handle database;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final Map<String, AtomicLong> rows = new ConcurrentHashMap<>();
        volatile SeedRun.StatusEnum status = SeedRun.StatusEnum.QUEUED;
        volatile OffsetDateTime startedAt;
        volatile OffsetDateTime finishedAt;
        volatile long sizeBefore;
        volatile String error;

        Run(SeedRequest request, Handle database) {
            this.request = request;
            this.database = database;
        }

        void add(String table, long count) {
            rows.computeIfAbsent(table, key -> new AtomicLong()).addAndGet(count);
        }
    }

    public SeedRun start(SeedRequest request) {
        SeedPlan plan = SeedPlan.of(request);
        Handle database = databases.get(request.getDatabase());
        Busy.Lease lease = busy.acquire(request.getDatabase(), "a seed run");
        Run run;
        try {
            Boolean empty = database.jdbc().sql("SELECT NOT EXISTS (SELECT 1 FROM app_user)").query(Boolean.class).single();
            if (!Boolean.TRUE.equals(empty)) {
                throw new ConflictException("The database '" + request.getDatabase() + "' contains data already: reset it first");
            }
            run = new Run(request, database);
            run.sizeBefore = size(database);
        } catch (RuntimeException e) {
            lease.close();
            throw e;
        }
        runs.put(run.id, run);
        controller.submit(() -> {
            try (lease) {
                execute(run, plan);
            }
        });
        return view(run);
    }

    public List<SeedRun> list() {
        return runs.values().stream()
                .sorted(Comparator.comparing((Run r) -> r.startedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(this::view)
                .toList();
    }

    public SeedRun get(UUID id) {
        return view(find(id));
    }

    public SeedRun cancel(UUID id) {
        Run run = find(id);
        run.cancelled.set(true);
        return view(run);
    }

    private Run find(UUID id) {
        Run run = runs.get(id);
        if (run == null) {
            throw new NotFoundException("No seed run " + id);
        }
        return run;
    }

    private SeedRun view(Run run) {
        SeedRun view = new SeedRun(run.id, run.request.getDatabase(), run.status, run.request);
        view.setStartedAt(run.startedAt);
        view.setFinishedAt(run.finishedAt);
        Map<String, Long> rows = new LinkedHashMap<>();
        run.rows.forEach((table, count) -> rows.put(table, count.get()));
        view.setRowsWritten(rows);
        view.setBytesWritten(run.status == SeedRun.StatusEnum.RUNNING ? Math.max(0, size(run.database) - run.sizeBefore) : bytes(run));
        view.setError(run.error);
        return view;
    }

    private final Map<UUID, Long> finalBytes = new ConcurrentHashMap<>();

    private long bytes(Run run) {
        return finalBytes.getOrDefault(run.id, 0L);
    }

    private static long size(Handle database) {
        return database.jdbc().sql("SELECT pg_database_size(current_database())").query(Long.class).single();
    }

    // --- the run ------------------------------------------------------------------------------------------------

    private void execute(Run run, SeedPlan plan) {
        run.startedAt = OffsetDateTime.now();
        run.status = SeedRun.StatusEnum.RUNNING;
        SeedSql sql = new SeedSql(plan);
        try {
            try (Connection connection = run.database.dataSource().getConnection()) {
                prepare(connection, sql);
                transaction(connection, () -> {
                    List<String> statements = sql.base();
                    String[] tables = {"app_user", "mailbox", "folder", "folder", "folder", "label"};
                    try (Statement statement = connection.createStatement()) {
                        for (int i = 0; i < statements.size(); i++) {
                            run.add(tables[i], statement.executeUpdate(statements.get(i)));
                        }
                    }
                });
            }
            writeMessages(run, plan, sql);
            if (run.cancelled.get()) {
                run.status = SeedRun.StatusEnum.CANCELLED;
            } else {
                finish(run, sql);
                run.status = SeedRun.StatusEnum.COMPLETED;
            }
        } catch (Exception e) {
            log.error("Seed run {} failed", run.id, e);
            run.error = e.getMessage();
            run.status = SeedRun.StatusEnum.FAILED;
        } finally {
            run.finishedAt = OffsetDateTime.now();
            finalBytes.put(run.id, Math.max(0, size(run.database) - run.sizeBefore));
        }
    }

    /** Creates the pools of text and binary content of this connection (they live as long as the connection). */
    private static void prepare(Connection connection, SeedSql sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String pool : sql.pools()) {
                statement.execute(pool);
            }
        }
    }

    private void writeMessages(Run run, SeedPlan plan, SeedSql sql) throws Exception {
        List<long[]> blocks = blocks(plan, sql);
        AtomicLong next = new AtomicLong();
        AtomicBoolean failed = new AtomicBoolean();
        List<Throwable> errors = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            threads.add(Thread.ofPlatform().name("seed-" + w).start(() -> {
                try (Connection connection = run.database.dataSource().getConnection()) {
                    prepare(connection, sql);
                    while (!failed.get() && !run.cancelled.get()) {
                        int index = (int) next.getAndIncrement();
                        if (index >= blocks.size() || reachedSize(run, plan)) {
                            return;
                        }
                        long[] block = blocks.get(index);
                        transaction(connection, () -> writeBlock(run, connection, sql, block[0], block[1]));
                    }
                } catch (Throwable e) {
                    failed.set(true);
                    synchronized (errors) {
                        errors.add(e);
                    }
                }
            }));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException(errors.get(0).getMessage(), errors.get(0));
        }
    }

    private static boolean reachedSize(Run run, SeedPlan plan) {
        return plan.stopAtSizeBytes() != null && size(run.database) >= plan.stopAtSizeBytes();
    }

    /** Cuts the users (by rank) into blocks of about the same number of messages. */
    private static List<long[]> blocks(SeedPlan plan, SeedSql sql) {
        List<long[]> blocks = new ArrayList<>();
        long first = 1;
        while (first <= plan.users()) {
            long last = first;
            while (last < plan.users() && last - first + 1 < BLOCK_USERS_MAX
                    && sql.approximateBoundary(last + 1) - sql.approximateBoundary(first) < BLOCK_MESSAGES) {
                last++;
            }
            blocks.add(new long[] {first, last});
            first = last + 1;
        }
        return blocks;
    }

    private static void writeBlock(Run run, Connection connection, SeedSql sql, long firstRank, long lastRank) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            long low;
            long high;
            try (var bounds = statement.executeQuery(sql.bounds(firstRank, lastRank))) {
                bounds.next();
                low = bounds.getLong("low");
                high = bounds.getLong("high");
            }
            if (high <= low) {
                return;
            }
            run.add("message", statement.executeUpdate(sql.messages(firstRank, lastRank)));
            run.add("message_recipient", statement.executeUpdate(sql.recipients(low, high)));
            run.add("attachment", statement.executeUpdate(sql.attachments(low, high)));
            String links = sql.labelLinks(low, high);
            if (links != null) {
                run.add("message_label", statement.executeUpdate(links));
            }
        }
    }

    private void finish(Run run, SeedSql sql) throws SQLException {
        try (Connection connection = run.database.dataSource().getConnection(); Statement statement = connection.createStatement()) {
            for (String command : sql.finish()) {
                statement.execute(command);
            }
        }
    }

    // --- one transaction on a connection -----------------------------------------------------------------------

    @FunctionalInterface
    private interface Work {
        void run() throws SQLException;
    }

    private static void transaction(Connection connection, Work work) throws SQLException {
        connection.setAutoCommit(false);
        try {
            work.run();
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    @PreDestroy
    void close() {
        runs.values().forEach(run -> run.cancelled.set(true));
        controller.close();
    }
}
