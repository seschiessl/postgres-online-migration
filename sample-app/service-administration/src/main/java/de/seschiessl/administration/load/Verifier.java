package de.seschiessl.administration.load;

import de.seschiessl.administration.api.model.Verification;
import de.seschiessl.administration.api.model.VerificationExamplesInner;
import de.seschiessl.administration.db.Databases;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Looks for every acknowledged write of a load run in a database (K3 of the thesis: no lost and no duplicated changes). The
 * records are found by the {@code clientRef} that the generator chose; they must be there exactly once, with the id that the service
 * answered and the content that was sent.
 */
@Service
public class Verifier {

    private static final int CHUNK = 2000;
    private static final int EXAMPLES = 20;

    private final LoadService loads;
    private final Databases databases;

    public Verifier(LoadService loads, Databases databases) {
        this.loads = loads;
        this.databases = databases;
    }

    private record Found(long userId, long id, String hash) {
    }

    public Verification verify(UUID runId, String alias) {
        RunState run = loads.state(runId);
        var database = databases.get(alias);

        List<RunState.Written> acknowledged = new ArrayList<>();
        long unknown = 0;
        for (RunState.Written written : run.writes.values()) {
            switch (written.state) {
                case ACKNOWLEDGED -> acknowledged.add(written);
                case UNKNOWN -> unknown++;
                case DELETED -> {
                }
            }
        }
        long found = 0;
        long missing = 0;
        long duplicated = 0;
        long different = 0;
        List<VerificationExamplesInner> examples = new ArrayList<>();

        try (Connection connection = database.dataSource().getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT user_id, client_ref, id, md5(subject || E'\\n' || coalesce(body, '')) FROM message WHERE client_ref = ANY (?)")) {
            for (int from = 0; from < acknowledged.size(); from += CHUNK) {
                List<RunState.Written> chunk = acknowledged.subList(from, Math.min(acknowledged.size(), from + CHUNK));
                Array references = connection.createArrayOf("text", chunk.stream().map(w -> w.clientRef).toArray());
                statement.setArray(1, references);
                Map<String, List<Found>> byReference = new HashMap<>();
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        byReference.computeIfAbsent(rows.getString(2), key -> new ArrayList<>())
                                .add(new Found(rows.getLong(1), rows.getLong(3), rows.getString(4)));
                    }
                }
                for (RunState.Written written : chunk) {
                    List<Found> rows = byReference.getOrDefault(written.clientRef, List.of()).stream()
                            .filter(row -> row.userId() == written.userId).toList();
                    if (rows.isEmpty()) {
                        missing++;
                        example(examples, written, VerificationExamplesInner.ProblemEnum.MISSING);
                    } else if (rows.size() > 1) {
                        duplicated++;
                        example(examples, written, VerificationExamplesInner.ProblemEnum.DUPLICATED);
                    } else if (written.messageId != null && rows.get(0).id() != written.messageId || !rows.get(0).hash().equals(written.hash)) {
                        different++;
                        example(examples, written, VerificationExamplesInner.ProblemEnum.DIFFERENT);
                    } else {
                        found++;
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The verification failed: " + e.getMessage(), e);
        }
        Verification result = new Verification((long) acknowledged.size(), found, missing, duplicated, different, unknown);
        result.setExamples(examples);
        return result;
    }

    private static void example(List<VerificationExamplesInner> examples, RunState.Written written, VerificationExamplesInner.ProblemEnum problem) {
        if (examples.size() < EXAMPLES) {
            VerificationExamplesInner example = new VerificationExamplesInner(written.messageId == null ? 0L : written.messageId, problem);
            example.setClientRef(written.clientRef);
            examples.add(example);
        }
    }
}
