package de.seschiessl.administration.run;

import de.seschiessl.administration.db.Errors.ConflictException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * One thing at a time per database: a seed, a reset, a load run or a check on a database exclude each other (a reset
 * during a load run, or a second seed into the same tables, would give meaningless results).
 */
@Component
public class Busy {

    /** Held while the work runs; {@link #close()} frees the database. */
    public interface Lease extends AutoCloseable {
        @Override
        void close();
    }

    private final Map<String, String> held = new ConcurrentHashMap<>();

    /** Reserves the database for {@code what}; 409 if something else holds it. */
    public Lease acquire(String alias, String what) {
        String current = held.putIfAbsent(alias, what);
        if (current != null) {
            throw new ConflictException("The database '" + alias + "' is busy: " + current);
        }
        return () -> held.remove(alias, what);
    }

    /** What holds the database at the moment, or null. */
    public String holder(String alias) {
        return held.get(alias);
    }
}
