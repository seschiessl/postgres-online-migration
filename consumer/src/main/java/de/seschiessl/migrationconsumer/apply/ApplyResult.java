package de.seschiessl.migrationconsumer.apply;

/**
 * @param applied          events written
 * @param skippedConflicts events skipped because they violated a constraint (not in strict mode)
 * @param skippedMissing   updates with an unchanged large value for a row that is not there (not in strict mode)
 * @param skippedTargetWrites events skipped because the application has written the row on the target (mode TARGET_LEADS only)
 * @param attempts         how often the transaction was tried (more than 1: a deadlock, a lost connection)
 * @param alreadyApplied   the transaction had been applied before (Debezium sent it again), nothing was written
 */
public record ApplyResult(int applied, int skippedConflicts, int skippedMissing, int skippedTargetWrites, int attempts, boolean alreadyApplied) {

    static ApplyResult already() {
        return new ApplyResult(0, 0, 0, 0, 1, true);
    }
}
