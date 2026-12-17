package de.seschiessl.administration.reset;

import de.seschiessl.administration.api.model.ResetRequest;
import de.seschiessl.administration.api.model.ResetResult;
import de.seschiessl.administration.db.Databases;
import de.seschiessl.administration.db.Errors.BadRequestException;
import de.seschiessl.administration.db.Tables;
import de.seschiessl.administration.run.Busy;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Empties the tables of the application. The schema and the history of Flyway stay: the application runs on after a reset. */
@Service
public class ResetService {

    private final Databases databases;
    private final Busy busy;

    public ResetService(Databases databases, Busy busy) {
        this.databases = databases;
        this.busy = busy;
    }

    public ResetResult reset(ResetRequest request) {
        String alias = request.getDatabase();
        if (!("RESET " + alias).equals(request.getConfirm())) {
            throw new BadRequestException("confirm must be 'RESET " + alias + "'");
        }
        var database = databases.get(alias);
        try (Busy.Lease lease = busy.acquire(alias, "a reset")) {
            long started = System.nanoTime();
            List<String> tables = new ArrayList<>(Tables.ALL);
            // RESTART IDENTITY needs the ownership of the sequences, which belongs to the role of service-mailbox: the sequences
            // are set back with setval, which needs the right to update them only.
            new TransactionTemplate(new DataSourceTransactionManager(database.dataSource())).executeWithoutResult(status -> {
                database.jdbc().sql("TRUNCATE " + String.join(", ", tables) + " CASCADE").update();
                for (String table : Tables.WITH_SEQUENCE) {
                    database.jdbc().sql("SELECT setval(pg_get_serial_sequence('" + table + "', 'id'), 1, false)").query().singleRow();
                }
            });
            return new ResetResult(alias, tables, (System.nanoTime() - started) / 1_000_000);
        }
    }
}
