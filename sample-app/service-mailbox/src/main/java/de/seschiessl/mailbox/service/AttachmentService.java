package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.api.model.Attachment;
import de.seschiessl.mailbox.service.Errors.NotFoundException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AttachmentService {

    /** An attachment with its content. */
    public record Content(String filename, MediaType contentType, byte[] bytes) {
    }

    private final JdbcClient jdbc;
    private final Access access;

    public AttachmentService(JdbcClient jdbc, Access access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    @Transactional
    public Attachment add(long userId, long messageId, String filename, String contentType, byte[] bytes) {
        requireMessage(userId, messageId);
        long id = jdbc.sql("""
                INSERT INTO attachment (message_id, filename, content_type, size_bytes, content)
                VALUES (:message, :filename, :contentType, :size, :content) RETURNING id
                """)
                .param("message", messageId).param("filename", filename).param("contentType", contentType)
                .param("size", (long) bytes.length).param("content", bytes)
                .query(Long.class).single();
        jdbc.sql("UPDATE message SET has_attachments = true, size_bytes = size_bytes + :size WHERE id = :id")
                .param("size", (long) bytes.length).param("id", messageId).update();
        access.adjustCounters(userId, 0, bytes.length, 0);

        Attachment attachment = new Attachment();
        attachment.setId(id);
        attachment.setFilename(filename);
        attachment.setContentType(contentType);
        attachment.setSizeBytes((long) bytes.length);
        return attachment;
    }

    @Transactional(readOnly = true)
    public Content get(long userId, long messageId, long attachmentId) {
        requireMessage(userId, messageId);
        return jdbc.sql("SELECT filename, content_type, content FROM attachment WHERE id = :id AND message_id = :message")
                .param("id", attachmentId).param("message", messageId)
                .query((rs, n) -> new Content(rs.getString("filename"), MediaType.parseMediaType(rs.getString("content_type")),
                        rs.getBytes("content")))
                .optional()
                .orElseThrow(() -> new NotFoundException("Attachment " + attachmentId + " not found"));
    }

    private void requireMessage(long userId, long messageId) {
        boolean ours = jdbc.sql("SELECT EXISTS (SELECT 1 FROM message WHERE id = :id AND user_id = :userId)")
                .param("id", messageId).param("userId", userId).query(Boolean.class).single();
        if (!ours) {
            throw new NotFoundException("Message " + messageId + " not found");
        }
    }
}
