package de.seschiessl.administration.api;

import de.seschiessl.administration.api.model.ConsistencyCheck;
import de.seschiessl.administration.api.model.ConsistencyCheckRequest;
import de.seschiessl.administration.api.model.LoadRun;
import de.seschiessl.administration.api.model.LoadRunRequest;
import de.seschiessl.administration.api.model.RunEvent;
import de.seschiessl.administration.api.model.RunEventCreate;
import de.seschiessl.administration.api.model.Verification;
import de.seschiessl.administration.api.model.VerificationRequest;
import de.seschiessl.administration.consistency.ConsistencyService;
import de.seschiessl.administration.load.LoadService;
import de.seschiessl.administration.load.Verifier;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** Load runs, their events and verification, and the consistency checks. */
@RestController
public class LoadController implements LoadRunsApi, ConsistencyApi {

    private static final MediaType CSV = new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8);

    private final LoadService loads;
    private final Verifier verifier;
    private final ConsistencyService consistency;

    public LoadController(LoadService loads, Verifier verifier, ConsistencyService consistency) {
        this.loads = loads;
        this.verifier = verifier;
        this.consistency = consistency;
    }

    @Override
    public ResponseEntity<LoadRun> startLoadRun(LoadRunRequest loadRunRequest) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(loads.start(loadRunRequest));
    }

    @Override
    public ResponseEntity<List<LoadRun>> listLoadRuns() {
        return ResponseEntity.ok(loads.list());
    }

    @Override
    public ResponseEntity<LoadRun> getLoadRun(UUID runId) {
        return ResponseEntity.ok(loads.get(runId));
    }

    @Override
    public ResponseEntity<LoadRun> stopLoadRun(UUID runId) {
        return ResponseEntity.ok(loads.stop(runId));
    }

    @Override
    public ResponseEntity<String> getLoadRunRequests(UUID runId) {
        return ResponseEntity.ok().contentType(CSV).body(loads.requestsCsv(runId));
    }

    @Override
    public ResponseEntity<RunEvent> addLoadRunEvent(UUID runId, RunEventCreate runEventCreate) {
        return ResponseEntity.status(HttpStatus.CREATED).body(loads.addEvent(runId, runEventCreate));
    }

    @Override
    public ResponseEntity<List<RunEvent>> listLoadRunEvents(UUID runId) {
        return ResponseEntity.ok(loads.events(runId));
    }

    @Override
    public ResponseEntity<String> getLoadRunEvents(UUID runId) {
        return ResponseEntity.ok().contentType(CSV).body(loads.eventsCsv(runId));
    }

    @Override
    public ResponseEntity<Verification> verifyAcknowledgedWrites(UUID runId, VerificationRequest verificationRequest) {
        return ResponseEntity.ok(verifier.verify(runId, verificationRequest.getDatabase()));
    }

    @Override
    public ResponseEntity<ConsistencyCheck> startConsistencyCheck(ConsistencyCheckRequest consistencyCheckRequest) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(consistency.start(consistencyCheckRequest));
    }

    @Override
    public ResponseEntity<List<ConsistencyCheck>> listConsistencyChecks() {
        return ResponseEntity.ok(consistency.list());
    }

    @Override
    public ResponseEntity<ConsistencyCheck> getConsistencyCheck(UUID checkId) {
        return ResponseEntity.ok(consistency.get(checkId));
    }

    @Override
    public ResponseEntity<String> getConsistencyCheckCsv(UUID checkId) {
        return ResponseEntity.ok().contentType(CSV).body(consistency.csv(checkId));
    }
}
