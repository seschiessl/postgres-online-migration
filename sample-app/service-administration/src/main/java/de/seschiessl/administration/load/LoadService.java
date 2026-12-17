package de.seschiessl.administration.load;

import de.seschiessl.administration.api.model.LoadRun;
import de.seschiessl.administration.api.model.LoadRunRequest;
import de.seschiessl.administration.api.model.LoadSummary;
import de.seschiessl.administration.api.model.PartSummary;
import de.seschiessl.administration.api.model.Percentiles;
import de.seschiessl.administration.api.model.RunEvent;
import de.seschiessl.administration.api.model.RunEventCreate;
import de.seschiessl.administration.config.AdministrationProperties;
import de.seschiessl.administration.db.Errors.BadRequestException;
import de.seschiessl.administration.db.Errors.ConflictException;
import de.seschiessl.administration.db.Errors.NotFoundException;
import de.seschiessl.administration.mailbox.client.ApiClient;
import de.seschiessl.administration.mailbox.client.ApiException;
import de.seschiessl.administration.mailbox.client.ApiResponse;
import de.seschiessl.administration.mailbox.client.api.FoldersApi;
import de.seschiessl.administration.mailbox.client.api.MessagesApi;
import de.seschiessl.administration.mailbox.client.api.UsersApi;
import de.seschiessl.administration.mailbox.client.model.Message;
import de.seschiessl.administration.mailbox.client.model.MessageCreate;
import de.seschiessl.administration.mailbox.client.model.MessagePage;
import de.seschiessl.administration.mailbox.client.model.MessageUpdate;
import de.seschiessl.administration.mailbox.client.model.Recipient;
import de.seschiessl.administration.mailbox.client.model.User;
import de.seschiessl.administration.mailbox.client.model.UserPage;
import de.seschiessl.administration.seed.Vocabulary;
import jakarta.annotation.PreDestroy;
import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The load generator. Requests are started at a fixed rate whether the earlier ones are answered or not (open loop), and the
 * latency is measured from the planned start: a system that stalls shows its stall instead of slowing the generator down.
 */
@Service
public class LoadService {

    private static final Logger log = LoggerFactory.getLogger(LoadService.class);
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    static final String REQUESTS_HEADER = "zeit_utc,typ,endpunkt,status,latenz_ms,fehlercode,datenbank,datensatz_id";

    private final Path dataDir;
    private final Map<UUID, RunState> runs = new ConcurrentHashMap<>();
    private final ExecutorService controllers = Executors.newVirtualThreadPerTaskExecutor();

    public LoadService(AdministrationProperties properties) {
        this.dataDir = properties.dataDir().resolve("runs");
    }

    // --- the API ------------------------------------------------------------------------------------------------

    public LoadRun start(LoadRunRequest request) {
        Scenario scenario = Scenario.of(request.getScenario());
        try {
            URI.create(request.getBaseUrl().toString());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("baseUrl is not a valid address: " + e.getMessage());
        }
        if (runs.values().stream().anyMatch(RunState::active)) {
            throw new ConflictException("A load run is active already: stop it first");
        }
        RunState state = new RunState(request, scenario, dataDir);
        try {
            Files.createDirectories(state.directory);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create the directory of the run", e);
        }
        runs.put(state.id, state);
        Thread.ofPlatform().name("load-" + state.id.toString().substring(0, 8)).start(() -> new Engine(state).run());
        return view(state);
    }

    public List<LoadRun> list() {
        return runs.values().stream()
                .sorted(Comparator.comparing((RunState r) -> r.startedAt, Comparator.nullsFirst(Comparator.reverseOrder())))
                .map(this::view).toList();
    }

    public LoadRun get(UUID id) {
        return view(find(id));
    }

    public LoadRun stop(UUID id) {
        RunState run = find(id);
        if (run.active()) {
            run.stop.set(true);
            run.status = LoadRun.StatusEnum.STOPPING;
        }
        return view(run);
    }

    public RunEvent addEvent(UUID id, RunEventCreate create) {
        RunState run = find(id);
        RunEvent event = new RunEvent(OffsetDateTime.now(ZoneOffset.UTC), create.getEvent());
        event.setDetails(create.getDetails());
        run.events.add(event);
        return event;
    }

    public List<RunEvent> events(UUID id) {
        return List.copyOf(find(id).events);
    }

    public String eventsCsv(UUID id) {
        StringBuilder csv = new StringBuilder("zeit_utc,ereignis,details\n");
        for (RunEvent event : find(id).events) {
            csv.append(TIME.format(event.getTime())).append(',').append(event.getEvent().getValue()).append(',')
                    .append(quote(event.getDetails())).append('\n');
        }
        return csv.toString();
    }

    public String requestsCsv(UUID id) {
        RunState run = find(id);
        try {
            return Files.readString(run.directory.resolve("requests.csv"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return REQUESTS_HEADER + "\n";
        }
    }

    RunState find(UUID id) {
        RunState run = runs.get(id);
        if (run == null) {
            throw new NotFoundException("No load run " + id);
        }
        return run;
    }

    private static String quote(String value) {
        if (value == null) {
            return "";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private LoadRun view(RunState run) {
        LoadRun view = new LoadRun(run.id, run.status, run.request);
        view.setStartedAt(run.startedAt);
        view.setFinishedAt(run.finishedAt);
        view.setError(run.error);
        view.setSummary(summary(run));
        return view;
    }

    private static LoadSummary summary(RunState run) {
        PartSummary reads = part(run.readLatency, run.readFailed.sum());
        PartSummary writes = part(run.writeLatency, run.writeFailed.sum());
        LoadSummary summary = new LoadSummary();
        summary.setRequests(reads.getRequests() + writes.getRequests());
        summary.setFailed(reads.getFailed() + writes.getFailed());
        summary.setReads(reads);
        summary.setWrites(writes);
        Map<String, Long> byCode = new TreeMap<>();
        run.errorsByCode.forEach((code, count) -> byCode.put(code, count.sum()));
        summary.setErrorsByCode(byCode);
        Map<String, Long> byDatabase = new TreeMap<>();
        run.requestsByDatabase.forEach((database, count) -> byDatabase.put(database, count.sum()));
        summary.setRequestsByDatabase(byDatabase);
        return summary;
    }

    private static PartSummary part(Histogram histogram, long failed) {
        PartSummary part = new PartSummary();
        part.setRequests(histogram.count());
        part.setFailed(failed);
        Percentiles percentiles = new Percentiles();
        percentiles.setP50(ms(histogram.percentileMs(0.50)));
        percentiles.setP95(ms(histogram.percentileMs(0.95)));
        percentiles.setP99(ms(histogram.percentileMs(0.99)));
        percentiles.setMax(ms(histogram.maxMs()));
        part.setLatencyMs(percentiles);
        return part;
    }

    private static BigDecimal ms(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP);
    }

    @PreDestroy
    void close() {
        runs.values().forEach(run -> run.stop.set(true));
        controllers.close();
    }

    // --- the engine ---------------------------------------------------------------------------------------------

    /** The outcome of one request. */
    private record Outcome(String code, Long recordId, String database, String operation) {
        Outcome(String code, Long recordId, String database) {
            this(code, recordId, database, null);
        }

        /** The same outcome for another operation (an operation without a record to work on reads a list instead). */
        Outcome as(String operation) {
            return new Outcome(code, recordId, database, operation);
        }

        boolean ok() {
            return code == null;
        }
    }

    /** What the scheduler decided for one request. */
    private record Task(long sequence, long due, Instant wall, boolean warmup, String operation, long userId, long random) {
    }

    private final class Engine {

        private final RunState run;
        private final Scenario scenario;
        private final String prefix;
        private ApiClient client;
        private UsersApi users;
        private MessagesApi messages;
        private FoldersApi folders;
        private ExecutorService workers;
        private ExecutorService clientExecutor;
        private long[] userIds;
        private double[] userCumulative;

        Engine(RunState run) {
            this.run = run;
            this.scenario = run.scenario;
            this.prefix = run.id.toString().substring(0, 8);
        }

        void run() {
            Thread writer = null;
            AtomicBoolean writerDone = new AtomicBoolean();
            // The run is over for the outside only when its files are complete: the status is set at the very end.
            LoadRun.StatusEnum result;
            try {
                workers = Executors.newVirtualThreadPerTaskExecutor();
                // The client has its own executor: it needs it for the requests that are still open when the run ends.
                clientExecutor = Executors.newVirtualThreadPerTaskExecutor();
                HttpClient.Builder http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                        .executor(clientExecutor).connectTimeout(Duration.ofMillis(scenario.timeoutMs()));
                client = new ApiClient(http, ApiClient.createDefaultObjectMapper(), run.request.getBaseUrl().toString());
                client.setReadTimeout(Duration.ofMillis(scenario.timeoutMs()));
                users = new UsersApi(client);
                messages = new MessagesApi(client);
                folders = new FoldersApi(client);

                loadUsers();
                writer = startWriter(writerDone);
                schedule();
                result = run.stop.get() ? LoadRun.StatusEnum.STOPPED : LoadRun.StatusEnum.COMPLETED;
            } catch (Exception e) {
                log.error("Load run {} failed", run.id, e);
                run.error = e.getMessage();
                result = LoadRun.StatusEnum.FAILED;
            } finally {
                if (workers != null) {
                    workers.shutdown();
                    try {
                        workers.awaitTermination(scenario.timeoutMs() + 5000L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (clientExecutor != null) {
                    clientExecutor.shutdown();
                }
                writerDone.set(true);
                if (writer != null) {
                    try {
                        writer.join(30_000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                writeWrites();
                run.finishedAt = OffsetDateTime.now(ZoneOffset.UTC);
            }
            run.status = result;
        }

        /** The users that the load picks from: the first ones (lowest ids) that exist, in the order of their rank. */
        private void loadUsers() throws ApiException {
            List<Long> ids = new ArrayList<>();
            String cursor = null;
            while (ids.size() < scenario.sampleSize()) {
                UserPage page = users.listUsersWithHttpInfo(200, cursor).getData();
                for (User user : page.getItems()) {
                    if (ids.size() < scenario.sampleSize()) {
                        ids.add(user.getId());
                    }
                }
                cursor = page.getNextCursor();
                if (cursor == null || page.getItems().isEmpty()) {
                    break;
                }
            }
            if (ids.isEmpty()) {
                throw new IllegalStateException("The service has no users: seed the database first");
            }
            userIds = ids.stream().mapToLong(Long::longValue).toArray();
            userCumulative = new double[userIds.length];
            double sum = 0;
            for (int i = 0; i < userIds.length; i++) {
                sum += scenario.zipf() ? 1.0 / Math.pow(i + 1, scenario.zipfExponent()) : 1.0;
                userCumulative[i] = sum;
            }
        }

        private long pickUser(double uniform) {
            double target = uniform * userCumulative[userCumulative.length - 1];
            int low = 0;
            int high = userCumulative.length - 1;
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (userCumulative[middle] > target) {
                    high = middle;
                } else {
                    low = middle + 1;
                }
            }
            return userIds[low];
        }

        // --- the schedule: one request every 1/rate seconds, planned, not waited for ---

        private void schedule() throws InterruptedException {
            SplittableRandom random = new SplittableRandom(scenario.seed());
            Semaphore permits = new Semaphore(scenario.maxInFlight());
            long warmupNanos = scenario.warmup().toNanos();
            long totalNanos = warmupNanos + scenario.duration().toNanos();
            double gap = 1_000_000_000.0 / scenario.rate();
            long start = System.nanoTime();
            Instant startWall = Instant.now();
            run.startedAt = OffsetDateTime.ofInstant(startWall, ZoneOffset.UTC);
            run.status = warmupNanos > 0 ? LoadRun.StatusEnum.WARMING_UP : LoadRun.StatusEnum.RUNNING;
            boolean warm = warmupNanos > 0;

            for (long sequence = 0;; sequence++) {
                long offset = (long) (sequence * gap);
                if (offset >= totalNanos || run.stop.get()) {
                    break;
                }
                long due = start + offset;
                for (long wait = due - System.nanoTime(); wait > 0 && !run.stop.get(); wait = due - System.nanoTime()) {
                    LockSupport.parkNanos(wait);
                }
                if (run.stop.get()) {
                    break;
                }
                if (warm && offset >= warmupNanos) {
                    warm = false;
                    run.status = LoadRun.StatusEnum.RUNNING;
                }
                Task task = new Task(sequence, due, startWall.plusNanos(offset), warm, scenario.pickOperation(random.nextDouble()),
                        pickUser(random.nextDouble()), random.nextLong());
                if (!permits.tryAcquire()) {
                    // The generator is not allowed to start more requests: that is a failure of the system under test.
                    record(task, new Outcome("limit", null, null), System.nanoTime());
                    continue;
                }
                workers.execute(() -> {
                    try {
                        Outcome outcome = execute(task);
                        record(task, outcome, System.nanoTime());
                    } finally {
                        permits.release();
                    }
                });
            }
        }

        // --- the operations ---

        private Outcome execute(Task task) {
            String operation = task.operation();
            SplittableRandom random = new SplittableRandom(task.random());
            try {
                switch (operation) {
                    case "createMessage":
                        return create(task, random);
                    case "updateMessage": {
                        RunState.Written written = run.peekAlive(random.nextLong());
                        if (written == null) {
                            return fallback(task);
                        }
                        MessageUpdate update = new MessageUpdate().read(random.nextBoolean()).starred(random.nextBoolean());
                        ApiResponse<Message> response = messages.updateMessageWithHttpInfo(written.userId, written.messageId, update);
                        return done(response.getHeaders(), written.messageId);
                    }
                    case "deleteMessage": {
                        RunState.Written written = run.takeAlive(random.nextLong());
                        return written == null ? fallback(task) : delete(written);
                    }
                    case "getMessage": {
                        long[] known = run.pickKnown(random.nextLong());
                        if (known == null) {
                            return fallback(task);
                        }
                        ApiResponse<Message> response = messages.getMessageWithHttpInfo(known[0], known[1]);
                        return done(response.getHeaders(), null);
                    }
                    case "searchMessages": {
                        String word = Vocabulary.WORDS.get(random.nextInt(Vocabulary.WORDS.size()));
                        return done(messages.searchMessagesWithHttpInfo(task.userId(), word, 20).getHeaders(), null);
                    }
                    case "listFolders":
                        return done(folders.listFoldersWithHttpInfo(task.userId()).getHeaders(), null);
                    case "getMailbox":
                        return done(users.getMailboxWithHttpInfo(task.userId()).getHeaders(), null);
                    case "getUser":
                        return done(users.getUserWithHttpInfo(task.userId()).getHeaders(), null);
                    default:
                        return fallback(task);
                }
            } catch (ApiException e) {
                return failed(e);
            } catch (RuntimeException e) {
                return new Outcome("io", null, null);
            }
        }

        private Outcome fallback(Task task) {
            try {
                return list(task);
            } catch (ApiException e) {
                return failed(e).as("listMessages");
            }
        }

        private Outcome list(Task task) throws ApiException {
            ApiResponse<MessagePage> response = messages.listMessagesWithHttpInfo(task.userId(), 50, null, null, null, null);
            MessagePage page = response.getData();
            if (page != null && page.getItems() != null) {
                page.getItems().stream().limit(5).forEach(item -> run.learn(task.userId(), item.getId()));
            }
            return done(response.getHeaders(), null).as("listMessages");
        }

        private Outcome create(Task task, SplittableRandom random) {
            String clientRef = prefix + "-" + task.sequence();
            String subject = "Run " + prefix + " " + words(random, 3 + random.nextInt(5));
            String body = words(random, 60 + random.nextInt(500));
            List<Recipient> recipients = new ArrayList<>();
            for (int i = 0, n = 1 + random.nextInt(3); i < n; i++) {
                recipients.add(new Recipient().address("user" + random.nextInt(100_000) + "@example.org").kind(Recipient.KindEnum.TO));
            }
            MessageCreate create = new MessageCreate().from("load@example.org").recipients(recipients).subject(subject).body(body)
                    .clientRef(clientRef);
            String hash = md5(subject + "\n" + body);
            try {
                ApiResponse<Message> response = messages.createMessageWithHttpInfo(task.userId(), create);
                Long id = response.getData() == null ? null : response.getData().getId();
                RunState.Written written = new RunState.Written(task.userId(), clientRef, hash, id, RunState.WriteState.ACKNOWLEDGED);
                run.writes.put(clientRef, written);
                if (id != null) {
                    run.addAlive(written);
                }
                return done(response.getHeaders(), id);
            } catch (ApiException e) {
                Outcome outcome = failed(e);
                // A refusal (4xx, the 503 of the write freeze) did not write anything; no answer, or an error of the server, may have.
                if (!refused(outcome.code())) {
                    run.writes.put(clientRef, new RunState.Written(task.userId(), clientRef, hash, null, RunState.WriteState.UNKNOWN));
                }
                return outcome;
            }
        }

        private Outcome delete(RunState.Written written) {
            try {
                ApiResponse<Void> response = messages.deleteMessageWithHttpInfo(written.userId, written.messageId);
                written.state = RunState.WriteState.DELETED;
                run.markDeleted(written.messageId);
                return done(response.getHeaders(), written.messageId);
            } catch (ApiException e) {
                Outcome outcome = failed(e);
                if (refused(outcome.code())) {
                    run.addAlive(written);
                } else if (!"404".equals(outcome.code())) {
                    written.state = RunState.WriteState.UNKNOWN;
                }
                return new Outcome(outcome.code(), written.messageId, outcome.database());
            }
        }

        private boolean refused(String code) {
            return code != null && code.length() == 3 && (code.startsWith("4") || "503".equals(code));
        }

        private Outcome done(Map<String, List<String>> headers, Long id) {
            return new Outcome(null, id, database(headers));
        }

        private Outcome failed(ApiException e) {
            String database = e.getResponseHeaders() == null ? null : database(e.getResponseHeaders().map());
            if (e.getCode() > 0) {
                return new Outcome(String.valueOf(e.getCode()), null, database);
            }
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof HttpTimeoutException) {
                    return new Outcome("timeout", null, null);
                }
            }
            log.debug("Request without an answer", e);
            return new Outcome("io", null, null);
        }

        private String database(Map<String, List<String>> headers) {
            if (headers == null) {
                return null;
            }
            List<String> values = headers.get("X-Database");
            if (values == null || values.isEmpty()) {
                values = headers.get("x-database");
            }
            if (values == null || values.isEmpty()) {
                return null;
            }
            return switch (values.get(0)) {
                case "source" -> "quelle";
                case "target" -> "ziel";
                default -> values.get(0);
            };
        }

        // --- recording ---

        private void record(Task task, Outcome outcome, long end) {
            if (task.warmup()) {
                return;
            }
            String operation = outcome.operation() == null ? task.operation() : outcome.operation();
            boolean write = Scenario.isWrite(operation);
            long nanos = Math.max(0, end - task.due());
            (write ? run.writeLatency : run.readLatency).record(nanos);
            if (!outcome.ok()) {
                (write ? run.writeFailed : run.readFailed).increment();
                run.errorsByCode.computeIfAbsent(outcome.code(), key -> new LongAdder()).increment();
            }
            if (outcome.database() != null) {
                run.requestsByDatabase.computeIfAbsent(outcome.database(), key -> new LongAdder()).increment();
            }
            run.requestLines.add(TIME.format(task.wall()) + "," + (write ? "schreiben" : "lesen") + "," + operation + ","
                    + (outcome.ok() ? "ok" : "fehler") + "," + String.format(java.util.Locale.ROOT, "%.1f", nanos / 1_000_000.0) + ","
                    + (outcome.code() == null ? "" : outcome.code()) + "," + (outcome.database() == null ? "" : outcome.database()) + ","
                    + (outcome.recordId() == null ? "" : outcome.recordId()));
        }

        private Thread startWriter(AtomicBoolean done) throws IOException {
            BufferedWriter out = Files.newBufferedWriter(run.directory.resolve("requests.csv"), StandardCharsets.UTF_8);
            out.write(REQUESTS_HEADER);
            out.newLine();
            out.flush();
            return Thread.ofPlatform().name("load-writer").start(() -> {
                try (out) {
                    while (!done.get() || !run.requestLines.isEmpty()) {
                        String line;
                        int written = 0;
                        while ((line = run.requestLines.poll()) != null) {
                            out.write(line);
                            out.newLine();
                            written++;
                        }
                        out.flush();
                        if (written == 0) {
                            Thread.sleep(200);
                        }
                    }
                } catch (IOException | InterruptedException e) {
                    log.error("Cannot write the requests of run {}", run.id, e);
                }
            });
        }

        private void writeWrites() {
            try (BufferedWriter out = Files.newBufferedWriter(run.directory.resolve("writes.csv"), StandardCharsets.UTF_8)) {
                out.write("client_ref,user_id,message_id,status\n");
                for (RunState.Written written : run.writes.values()) {
                    out.write(written.clientRef + "," + written.userId + "," + (written.messageId == null ? "" : written.messageId) + ","
                            + written.state.name().toLowerCase(java.util.Locale.ROOT) + "\n");
                }
            } catch (IOException e) {
                log.error("Cannot write the writes of run {}", run.id, e);
            }
        }

        private static String words(SplittableRandom random, int count) {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < count; i++) {
                if (i > 0) {
                    text.append(' ');
                }
                text.append(Vocabulary.WORDS.get(random.nextInt(Vocabulary.WORDS.size())));
            }
            return text.toString();
        }
    }

    static String md5(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** For {@link Verifier}: the run with this id. */
    RunState state(UUID id) {
        return find(id);
    }
}
