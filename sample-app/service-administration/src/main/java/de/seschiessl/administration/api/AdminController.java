package de.seschiessl.administration.api;

import de.seschiessl.administration.api.model.DatabaseStats;
import de.seschiessl.administration.api.model.ResetRequest;
import de.seschiessl.administration.api.model.ResetResult;
import de.seschiessl.administration.api.model.SeedRequest;
import de.seschiessl.administration.api.model.SeedRun;
import de.seschiessl.administration.reset.ResetService;
import de.seschiessl.administration.seed.SeedService;
import de.seschiessl.administration.stats.StatsService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/** Seed, reset and stats. */
@RestController
public class AdminController implements SeedApi, ResetApi, StatsApi {

    private final SeedService seeds;
    private final ResetService resets;
    private final StatsService stats;

    public AdminController(SeedService seeds, ResetService resets, StatsService stats) {
        this.seeds = seeds;
        this.resets = resets;
        this.stats = stats;
    }

    @Override
    public ResponseEntity<SeedRun> startSeedRun(SeedRequest seedRequest) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(seeds.start(seedRequest));
    }

    @Override
    public ResponseEntity<List<SeedRun>> listSeedRuns() {
        return ResponseEntity.ok(seeds.list());
    }

    @Override
    public ResponseEntity<SeedRun> getSeedRun(UUID runId) {
        return ResponseEntity.ok(seeds.get(runId));
    }

    @Override
    public ResponseEntity<SeedRun> cancelSeedRun(UUID runId) {
        return ResponseEntity.ok(seeds.cancel(runId));
    }

    @Override
    public ResponseEntity<ResetResult> resetDatabase(ResetRequest resetRequest) {
        return ResponseEntity.ok(resets.reset(resetRequest));
    }

    @Override
    public ResponseEntity<DatabaseStats> getDatabaseStats(String alias, Boolean exact) {
        return ResponseEntity.ok(stats.stats(alias, Boolean.TRUE.equals(exact)));
    }
}
