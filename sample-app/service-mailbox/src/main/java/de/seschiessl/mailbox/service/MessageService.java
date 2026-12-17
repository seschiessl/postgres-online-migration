package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.api.model.Attachment;
import de.seschiessl.mailbox.api.model.Message;
import de.seschiessl.mailbox.api.model.MessageCreate;
import de.seschiessl.mailbox.api.model.MessagePage;
import de.seschiessl.mailbox.api.model.MessageSummary;
import de.seschiessl.mailbox.api.model.MessageUpdate;
import de.seschiessl.mailbox.api.model.Recipient;
import de.seschiessl.mailbox.domain.MessageEntity;
import de.seschiessl.mailbox.domain.RecipientEntity;
import de.seschiessl.mailbox.domain.RecipientKind;
import de.seschiessl.mailbox.domain.Repositories;
import de.seschiessl.mailbox.service.Cursors.MessageCursor;
import de.seschiessl.mailbox.service.Errors.BadRequestException;
import de.seschiessl.mailbox.service.Errors.NotFoundException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class MessageService {

    private static final int SNIPPET_LENGTH = 160;
    private static final TypeReference<Map<String, String>> HEADERS = new TypeReference<>() {
    };

    private static final String SUMMARY_COLUMNS =
            "m.id, m.folder_id, m.sender, m.subject, m.snippet, m.received_at, m.is_read, m.is_starred, m.has_attachments, m.size_bytes";

    private final Repositories.Messages messages;
    private final Repositories.Recipients recipients;
    private final JdbcClient jdbc;
    private final Access access;
    private final JsonMapper json;

    public MessageService(Repositories.Messages messages, Repositories.Recipients recipients, JdbcClient jdbc, Access access,
                          JsonMapper json) {
        this.messages = messages;
        this.recipients = recipients;
        this.jdbc = jdbc;
        this.access = access;
        this.json = json;
    }

    /** Stores a message: the message, its recipients and labels, and the counters of the mailbox, in one transaction. */
    @Transactional
    public Message create(long userId, MessageCreate in) {
        access.requireMailbox(userId);
        long folderId;
        if (in.getFolderId() != null) {
            access.requireFolder(userId, in.getFolderId());
            folderId = in.getFolderId();
        } else {
            folderId = access.inboxId(userId);
        }
        if (in.getInReplyTo() != null) {
            boolean ours = jdbc.sql("SELECT EXISTS (SELECT 1 FROM message WHERE id = :id AND user_id = :userId)")
                    .param("id", in.getInReplyTo()).param("userId", userId).query(Boolean.class).single();
            if (!ours) {
                throw new BadRequestException("The message " + in.getInReplyTo() + " that this one answers does not exist in this mailbox");
            }
        }
        List<Long> labelIds = distinct(in.getLabelIds());
        requireLabels(userId, labelIds);

        String body = in.getBody();
        String headersJson = json.writeValueAsString(in.getHeaders() == null ? Map.of() : in.getHeaders());
        boolean read = Boolean.TRUE.equals(in.getRead());

        MessageEntity entity = new MessageEntity();
        entity.setUserId(userId);
        entity.setFolderId(folderId);
        entity.setInReplyTo(in.getInReplyTo());
        entity.setSender(in.getFrom());
        entity.setSubject(in.getSubject());
        entity.setBody(body);
        entity.setSnippet(snippet(body));
        entity.setHeaders(headersJson);
        entity.setReceivedAt(in.getReceivedAt() == null ? Instant.now() : in.getReceivedAt().toInstant());
        entity.setRead(read);
        entity.setSizeBytes(bytes(in.getFrom()) + bytes(in.getSubject()) + bytes(body) + bytes(headersJson));
        entity.setClientRef(in.getClientRef());
        entity = messages.saveAndFlush(entity);

        for (Recipient recipient : in.getRecipients()) {
            RecipientEntity row = new RecipientEntity();
            row.setMessageId(entity.getId());
            row.setAddress(recipient.getAddress());
            row.setDisplayName(recipient.getDisplayName());
            row.setKind(RecipientKind.valueOf(recipient.getKind().getValue()));
            recipients.save(row);
        }
        setLabels(entity.getId(), labelIds);
        access.adjustCounters(userId, 1, entity.getSizeBytes(), read ? 0 : 1);
        return load(entity);
    }

    @Transactional(readOnly = true)
    public Message get(long userId, long messageId) {
        return load(owned(userId, messageId));
    }

    @Transactional
    public Message update(long userId, long messageId, MessageUpdate in) {
        MessageEntity entity = owned(userId, messageId);
        boolean wasRead = entity.isRead();
        if (in.getRead() != null) {
            entity.setRead(in.getRead());
        }
        if (in.getStarred() != null) {
            entity.setStarred(in.getStarred());
        }
        if (in.getFolderId() != null) {
            access.requireFolder(userId, in.getFolderId());
            entity.setFolderId(in.getFolderId());
        }
        if (in.getLabelIds() != null) {
            List<Long> labelIds = distinct(in.getLabelIds());
            requireLabels(userId, labelIds);
            setLabels(messageId, labelIds);
        }
        entity = messages.saveAndFlush(entity);
        if (wasRead != entity.isRead()) {
            access.adjustCounters(userId, 0, 0, entity.isRead() ? -1 : 1);
        }
        return load(entity);
    }

    @Transactional
    public void delete(long userId, long messageId) {
        MessageEntity entity = owned(userId, messageId);
        messages.delete(entity);
        messages.flush();
        access.adjustCounters(userId, -1, -entity.getSizeBytes(), entity.isRead() ? 0 : -1);
    }

    /** Newest first, in pages: the position is the time and the id of the last message of the previous page. */
    @Transactional(readOnly = true)
    public MessagePage list(long userId, int limit, String cursor, Long folderId, Long labelId, Boolean unread) {
        access.requireMailbox(userId);
        StringBuilder sql = new StringBuilder("SELECT " + SUMMARY_COLUMNS + " FROM message m WHERE m.user_id = :userId");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("userId", userId);
        if (folderId != null) {
            sql.append(" AND m.folder_id = :folderId");
            params.put("folderId", folderId);
        }
        if (labelId != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM message_label ml WHERE ml.message_id = m.id AND ml.label_id = :labelId)");
            params.put("labelId", labelId);
        }
        if (Boolean.TRUE.equals(unread)) {
            sql.append(" AND NOT m.is_read");
        }
        if (cursor != null) {
            MessageCursor position = MessageCursor.decode(cursor);
            sql.append(" AND (m.received_at, m.id) < (:cursorTime, :cursorId)");
            params.put("cursorTime", OffsetDateTime.ofInstant(position.receivedAt(), ZoneOffset.UTC));
            params.put("cursorId", position.id());
        }
        sql.append(" ORDER BY m.received_at DESC, m.id DESC LIMIT :limit");
        params.put("limit", limit + 1);

        List<MessageSummary> rows = jdbc.sql(sql.toString()).params(params).query((rs, n) -> summaryOf(rs)).list();
        boolean more = rows.size() > limit;
        List<MessageSummary> items = new ArrayList<>(rows.subList(0, Math.min(limit, rows.size())));
        MessagePage page = new MessagePage();
        page.setItems(items);
        if (more) {
            MessageSummary last = items.get(items.size() - 1);
            page.setNextCursor(new MessageCursor(last.getReceivedAt().toInstant(), last.getId()).encode());
        }
        return page;
    }

    @Transactional(readOnly = true)
    public List<MessageSummary> search(long userId, String query, int limit) {
        access.requireMailbox(userId);
        String text = query.strip();
        if (text.length() < 3) {
            throw new BadRequestException("The search text needs at least three characters");
        }
        String pattern = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql("SELECT " + SUMMARY_COLUMNS + """
                 FROM message m
                WHERE m.user_id = :userId AND (m.subject ILIKE :pattern OR m.body ILIKE :pattern)
                ORDER BY m.received_at DESC, m.id DESC
                LIMIT :limit
                """)
                .param("userId", userId).param("pattern", pattern).param("limit", limit)
                .query((rs, n) -> summaryOf(rs))
                .list();
    }

    private MessageEntity owned(long userId, long messageId) {
        return messages.findById(messageId)
                .filter(message -> message.getUserId().equals(userId))
                .orElseThrow(() -> new NotFoundException("Message " + messageId + " not found"));
    }

    private Message load(MessageEntity entity) {
        Message message = new Message();
        message.setId(entity.getId());
        message.setFolderId(entity.getFolderId());
        message.setFrom(entity.getSender());
        message.setSubject(entity.getSubject());
        message.setSnippet(entity.getSnippet());
        message.setReceivedAt(OffsetDateTime.ofInstant(entity.getReceivedAt(), ZoneOffset.UTC));
        message.setRead(entity.isRead());
        message.setStarred(entity.isStarred());
        message.setHasAttachments(entity.isHasAttachments());
        message.setSizeBytes(entity.getSizeBytes());
        message.setBody(entity.getBody());
        message.setInReplyTo(entity.getInReplyTo());
        message.setClientRef(entity.getClientRef());
        message.setHeaders(json.readValue(entity.getHeaders(), HEADERS));

        List<Recipient> recipientList = new ArrayList<>();
        for (RecipientEntity row : recipients.findByMessageIdOrderById(entity.getId())) {
            Recipient recipient = new Recipient();
            recipient.setAddress(row.getAddress());
            recipient.setDisplayName(row.getDisplayName());
            recipient.setKind(Recipient.KindEnum.fromValue(row.getKind().name()));
            recipientList.add(recipient);
        }
        message.setRecipients(recipientList);
        message.setLabelIds(jdbc.sql("SELECT label_id FROM message_label WHERE message_id = :id ORDER BY label_id")
                .param("id", entity.getId()).query(Long.class).list());
        message.setAttachments(jdbc.sql("SELECT id, filename, content_type, size_bytes FROM attachment WHERE message_id = :id ORDER BY id")
                .param("id", entity.getId())
                .query((rs, n) -> {
                    Attachment attachment = new Attachment();
                    attachment.setId(rs.getLong("id"));
                    attachment.setFilename(rs.getString("filename"));
                    attachment.setContentType(rs.getString("content_type"));
                    attachment.setSizeBytes(rs.getLong("size_bytes"));
                    return attachment;
                })
                .list());
        return message;
    }

    private void requireLabels(long userId, List<Long> labelIds) {
        if (labelIds.isEmpty()) {
            return;
        }
        long found = jdbc.sql("SELECT count(*) FROM label WHERE user_id = :userId AND id IN (:ids)")
                .param("userId", userId).param("ids", labelIds).query(Long.class).single();
        if (found != labelIds.size()) {
            throw new BadRequestException("A label does not exist in this mailbox");
        }
    }

    private void setLabels(long messageId, List<Long> labelIds) {
        jdbc.sql("DELETE FROM message_label WHERE message_id = :id").param("id", messageId).update();
        for (Long labelId : labelIds) {
            jdbc.sql("INSERT INTO message_label (message_id, label_id) VALUES (:message, :label)")
                    .param("message", messageId).param("label", labelId).update();
        }
    }

    private static List<Long> distinct(List<Long> ids) {
        return ids == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(ids));
    }

    private static String snippet(String body) {
        if (body == null) {
            return null;
        }
        String flat = body.strip().replaceAll("\\s+", " ");
        return flat.length() <= SNIPPET_LENGTH ? flat : flat.substring(0, SNIPPET_LENGTH);
    }

    private static long bytes(String text) {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static MessageSummary summaryOf(ResultSet rs) throws SQLException {
        MessageSummary summary = new MessageSummary();
        summary.setId(rs.getLong("id"));
        summary.setFolderId(rs.getLong("folder_id"));
        summary.setFrom(rs.getString("sender"));
        summary.setSubject(rs.getString("subject"));
        summary.setSnippet(rs.getString("snippet"));
        summary.setReceivedAt(rs.getObject("received_at", OffsetDateTime.class));
        summary.setRead(rs.getBoolean("is_read"));
        summary.setStarred(rs.getBoolean("is_starred"));
        summary.setHasAttachments(rs.getBoolean("has_attachments"));
        summary.setSizeBytes(rs.getLong("size_bytes"));
        return summary;
    }
}
