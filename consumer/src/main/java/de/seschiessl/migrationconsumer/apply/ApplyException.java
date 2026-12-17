package de.seschiessl.migrationconsumer.apply;

/** A transaction that cannot be applied. In strict mode this ends the run, with the transaction in the message. */
public class ApplyException extends RuntimeException {

    private final long txId;
    private final String sqlState;

    public ApplyException(long txId, String sqlState, String message, Throwable cause) {
        super("Transaction " + txId + " of the source cannot be applied" + (sqlState == null ? "" : " (SQLSTATE " + sqlState + ")") + ": " + message, cause);
        this.txId = txId;
        this.sqlState = sqlState;
    }

    public long txId() {
        return txId;
    }

    public String sqlState() {
        return sqlState;
    }
}
