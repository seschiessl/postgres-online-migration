package de.seschiessl.administration.stats;

import de.seschiessl.administration.api.model.DatabaseStats;
import de.seschiessl.administration.api.model.SequenceStats;
import de.seschiessl.administration.api.model.TableStats;
import de.seschiessl.administration.db.Databases;
import de.seschiessl.administration.db.Tables;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** The size of the database and of its tables. Exact row counts read the whole table, the estimates the statistics. */
@Service
public class StatsService {

    private final Databases databases;

    public StatsService(Databases databases) {
        this.databases = databases;
    }

    public DatabaseStats stats(String alias, boolean exact) {
        var jdbc = databases.get(alias).jdbc();
        long size = jdbc.sql("SELECT pg_database_size(current_database())").query(Long.class).single();
        List<TableStats> tables = new ArrayList<>();
        for (String table : Tables.ALL) {
            long rows = exact
                    ? jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single()
                    : jdbc.sql("SELECT coalesce((SELECT n_live_tup FROM pg_stat_user_tables WHERE relname = :t), 0)")
                            .param("t", table).query(Long.class).single();
            long total = jdbc.sql("SELECT pg_total_relation_size(CAST(:t AS regclass))").param("t", table).query(Long.class).single();
            tables.add(new TableStats(table, rows, exact, total));
        }
        List<SequenceStats> sequences = new ArrayList<>();
        for (String table : Tables.WITH_SEQUENCE) {
            String name = table + "_id_seq";
            SequenceStats sequence = new SequenceStats(name);
            String last = jdbc.sql("SELECT last_value::text FROM pg_sequences WHERE sequencename = :s")
                    .param("s", name).query(String.class).optional().orElse(null);
            sequence.setLastValue(last == null ? null : Long.valueOf(last));
            sequences.add(sequence);
        }
        return new DatabaseStats(alias, size, tables, sequences);
    }
}
