package de.seschiessl.migrationconsumer.app;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StatusController {

    private final ConsumerStatus status;

    public StatusController(ConsumerStatus status) {
        this.status = status;
    }

    /** Phase, mode, positions, lag, counters and the markers that have been applied (section 5 of docs/i3-design.md). */
    @GetMapping("/status")
    public Map<String, Object> status() {
        return status.view();
    }

    /**
     * The cutover without a write freeze: the target leads from now on. The consumer switches to mode TARGET_LEADS at the next
     * boundary between two transactions; {@code GET /status} shows {@code "mode": "TARGET_LEADS"} when it has (section 4.2 of docs/i3-design.md).
     */
    @PostMapping("/target-leads")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void targetLeads() {
        status.requestTargetLeads();
    }
}
