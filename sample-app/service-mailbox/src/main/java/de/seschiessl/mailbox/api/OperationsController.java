package de.seschiessl.mailbox.api;

import de.seschiessl.mailbox.api.model.Status;
import de.seschiessl.mailbox.api.model.WriteFreeze;
import de.seschiessl.mailbox.config.MailboxProperties;
import de.seschiessl.mailbox.web.WriteFreezeState;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** Used by the migration procedure: which database this instance serves, and the write freeze. */
@RestController
public class OperationsController implements OperationsApi {

    private final MailboxProperties properties;
    private final WriteFreezeState freeze;
    private final String version;

    public OperationsController(MailboxProperties properties, WriteFreezeState freeze, ObjectProvider<BuildProperties> build) {
        this.properties = properties;
        this.freeze = freeze;
        BuildProperties info = build.getIfAvailable();
        this.version = info == null ? "dev" : info.getVersion();
    }

    @Override
    public ResponseEntity<Status> getStatus() {
        return ResponseEntity.ok(status());
    }

    @Override
    public ResponseEntity<Status> setWriteFreeze(WriteFreeze writeFreeze) {
        freeze.set(writeFreeze.getEnabled(), writeFreeze.getRetryAfterSeconds() == null ? 5 : writeFreeze.getRetryAfterSeconds());
        return ResponseEntity.ok(status());
    }

    private Status status() {
        Status status = new Status();
        status.setDatabase(properties.databaseRole());
        status.setWriteFreeze(freeze.isFrozen());
        status.setWriteFreezeSince(freeze.since() == null ? null : OffsetDateTime.ofInstant(freeze.since(), ZoneOffset.UTC));
        status.setVersion(version);
        return status;
    }
}
