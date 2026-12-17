package de.seschiessl.administration.load;

import de.seschiessl.administration.api.model.LoadScenario;
import de.seschiessl.administration.api.model.UserSelection;
import de.seschiessl.administration.db.Errors.BadRequestException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The scenario of a load run, validated and as plain numbers. */
record Scenario(
        double rate,
        Duration duration,
        Duration warmup,
        List<String> operations,
        double[] cumulativeWeights,
        boolean zipf,
        double zipfExponent,
        int sampleSize,
        int timeoutMs,
        int maxInFlight,
        long seed) {

    static final Set<String> READS = Set.of("listMessages", "getMessage", "searchMessages", "listFolders", "getMailbox", "getUser");
    static final Set<String> WRITES = Set.of("createMessage", "updateMessage", "deleteMessage");

    static final Map<String, Double> DEFAULT_MIX = Map.of(
            "listMessages", 40.0, "getMessage", 25.0, "searchMessages", 5.0, "listFolders", 5.0,
            "createMessage", 15.0, "updateMessage", 8.0, "deleteMessage", 2.0);

    static Scenario of(LoadScenario scenario) {
        Duration duration = parse("duration", scenario.getDuration());
        Duration warmup = parse("warmup", scenario.getWarmup());
        if (duration.isZero() || duration.isNegative() || duration.compareTo(Duration.ofHours(6)) > 0) {
            throw new BadRequestException("duration must be between 1 millisecond and 6 hours");
        }
        if (warmup.isNegative()) {
            throw new BadRequestException("warmup must not be negative");
        }
        Map<String, Double> mix = new LinkedHashMap<>();
        if (scenario.getMix() == null || scenario.getMix().isEmpty()) {
            mix.putAll(DEFAULT_MIX);
        } else {
            for (Map.Entry<String, BigDecimal> entry : scenario.getMix().entrySet()) {
                if (!READS.contains(entry.getKey()) && !WRITES.contains(entry.getKey())) {
                    throw new BadRequestException("The operation '" + entry.getKey() + "' is not supported, only "
                            + READS + " and " + WRITES);
                }
                if (entry.getValue().signum() > 0) {
                    mix.put(entry.getKey(), entry.getValue().doubleValue());
                }
            }
        }
        if (mix.isEmpty()) {
            throw new BadRequestException("The mix has no operation with a weight above zero");
        }
        List<String> operations = List.copyOf(mix.keySet());
        double[] cumulative = new double[operations.size()];
        double sum = 0;
        for (int i = 0; i < cumulative.length; i++) {
            sum += mix.get(operations.get(i));
            cumulative[i] = sum;
        }
        UserSelection users = scenario.getUsers();
        boolean zipf = users == null || users.getDistribution() == UserSelection.DistributionEnum.ZIPF;
        double exponent = users == null ? 0.8 : users.getZipfExponent().doubleValue();
        int sample = users == null ? 1000 : users.getSampleSize();
        if (sample < 1 || sample > 100_000) {
            throw new BadRequestException("sampleSize must be between 1 and 100000");
        }
        if (scenario.getRequestTimeoutMs() < 1 || scenario.getMaxInFlight() < 1) {
            throw new BadRequestException("requestTimeoutMs and maxInFlight must be positive");
        }
        return new Scenario(scenario.getArrivalRatePerSecond().doubleValue(), duration, warmup, operations, cumulative, zipf, exponent,
                sample, scenario.getRequestTimeoutMs(), scenario.getMaxInFlight(), scenario.getSeed());
    }

    private static Duration parse(String name, String value) {
        try {
            return Duration.parse(value);
        } catch (DateTimeParseException e) {
            throw new BadRequestException(name + " is not an ISO 8601 duration (for example PT30M): " + value);
        }
    }

    String pickOperation(double uniform) {
        double target = uniform * cumulativeWeights[cumulativeWeights.length - 1];
        for (int i = 0; i < cumulativeWeights.length; i++) {
            if (target < cumulativeWeights[i]) {
                return operations.get(i);
            }
        }
        return operations.get(operations.size() - 1);
    }

    static boolean isWrite(String operation) {
        return WRITES.contains(operation);
    }
}
