package de.seschiessl.mailbox.web;

import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Whether the instance refuses writes: the {@code Schreibstopp} of a switch-over. Kept in memory, a restarted
 * instance accepts writes again.
 */
@Component
public class WriteFreezeState {

    private volatile boolean frozen;
    private volatile Instant since;
    private volatile int retryAfterSeconds = 5;

    public synchronized void set(boolean enabled, int retryAfterSeconds) {
        if (enabled && !frozen) {
            since = Instant.now();
        }
        if (!enabled) {
            since = null;
        }
        this.frozen = enabled;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public Instant since() {
        return since;
    }

    public int retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
