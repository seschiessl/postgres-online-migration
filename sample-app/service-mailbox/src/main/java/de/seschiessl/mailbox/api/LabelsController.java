package de.seschiessl.mailbox.api;

import de.seschiessl.mailbox.api.model.Label;
import de.seschiessl.mailbox.api.model.LabelCreate;
import de.seschiessl.mailbox.service.LabelService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LabelsController implements LabelsApi {

    private final LabelService labels;

    public LabelsController(LabelService labels) {
        this.labels = labels;
    }

    @Override
    public ResponseEntity<List<Label>> listLabels(Long userId) {
        return ResponseEntity.ok(labels.list(userId));
    }

    @Override
    public ResponseEntity<Label> createLabel(Long userId, LabelCreate labelCreate) {
        return ResponseEntity.status(HttpStatus.CREATED).body(labels.create(userId, labelCreate));
    }
}
