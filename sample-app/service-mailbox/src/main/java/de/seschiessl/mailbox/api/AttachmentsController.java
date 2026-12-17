package de.seschiessl.mailbox.api;

import de.seschiessl.mailbox.api.model.Attachment;
import de.seschiessl.mailbox.service.AttachmentService;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AttachmentsController implements AttachmentsApi {

    private final AttachmentService attachments;

    public AttachmentsController(AttachmentService attachments) {
        this.attachments = attachments;
    }

    @Override
    public ResponseEntity<Attachment> addAttachment(Long userId, Long messageId, String filename, Resource body, String contentType) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(attachments.add(userId, messageId, filename, contentType, body.getContentAsByteArray()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public ResponseEntity<Resource> getAttachment(Long userId, Long messageId, Long attachmentId) {
        AttachmentService.Content content = attachments.get(userId, messageId, attachmentId);
        return ResponseEntity.ok()
                .contentType(content.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(content.filename()).build().toString())
                .body(new ByteArrayResource(content.bytes()));
    }
}
