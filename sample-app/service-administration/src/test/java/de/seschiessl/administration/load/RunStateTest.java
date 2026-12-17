package de.seschiessl.administration.load;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** What the load generator reads: never a message that it has deleted itself (that would be a 404 of its own making). */
class RunStateTest {

    private static RunState state() {
        return new RunState(null, null, Path.of("unused"));
    }

    @Test
    void readsOnlyMessagesThatWereNotDeleted() {
        RunState run = state();
        for (long id = 1; id <= 100; id++) {
            run.learn(7, id);
        }
        // Every other message is deleted by the run, like the list of newest messages that contains the ones it created.
        for (long id = 2; id <= 100; id += 2) {
            run.markDeleted(id);
        }
        Random random = new Random(1);
        for (int i = 0; i < 5_000; i++) {
            long[] picked = run.pickKnown(random.nextLong());
            assertNotNull(picked, "a live message exists, so one is found");
            assertTrue(picked[1] % 2 == 1, "message " + picked[1] + " was deleted but is read");
        }
    }

    @Test
    void doesNotLearnAMessageThatIsAlreadyDeleted() {
        RunState run = state();
        run.markDeleted(5);
        run.learn(7, 5);
        assertNull(run.pickKnown(42), "the only message is a deleted one: nothing to read, the caller lists instead");
    }

    @Test
    void anUntouchedMessageIsStillPicked() {
        RunState run = state();
        run.learn(3, 30);
        assertArrayEquals(new long[] {3, 30}, run.pickKnown(0));
    }

    @Test
    void nothingKnownGivesNothing() {
        assertNull(state().pickKnown(1));
    }
}
