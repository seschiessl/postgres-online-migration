package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.service.Errors.NotFoundException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Existence and ownership checks, and the counters of the mailbox that every write keeps up to date. */
@Component
public class Access {

    private final JdbcClient jdbc;

    public Access(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void requireMailbox(long userId) {
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM mailbox WHERE user_id = :id)")
                .param("id", userId).query(Boolean.class).single();
        if (!exists) {
            throw new NotFoundException("User " + userId + " not found");
        }
    }

    public void requireFolder(long userId, long folderId) {
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM folder WHERE id = :id AND user_id = :userId)")
                .param("id", folderId).param("userId", userId).query(Boolean.class).single();
        if (!exists) {
            throw new NotFoundException("Folder " + folderId + " not found");
        }
    }

    public long inboxId(long userId) {
        return jdbc.sql("SELECT id FROM folder WHERE user_id = :id AND system AND name = 'Inbox'")
                .param("id", userId).query(Long.class).optional()
                .orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
    }

    /** Every write of a message changes these three counters in the same transaction. */
    public void adjustCounters(long userId, long messages, long bytes, long unread) {
        jdbc.sql("""
                UPDATE mailbox
                SET message_count = message_count + :messages,
                    used_bytes = used_bytes + :bytes,
                    unread_count = unread_count + :unread
                WHERE user_id = :userId
                """)
                .param("messages", messages).param("bytes", bytes).param("unread", unread).param("userId", userId)
                .update();
    }
}
