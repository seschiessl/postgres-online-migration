package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.api.model.Mailbox;
import de.seschiessl.mailbox.api.model.User;
import de.seschiessl.mailbox.api.model.UserCreate;
import de.seschiessl.mailbox.api.model.UserPage;
import de.seschiessl.mailbox.api.model.UserUpdate;
import de.seschiessl.mailbox.domain.Repositories;
import de.seschiessl.mailbox.domain.UserEntity;
import de.seschiessl.mailbox.service.Errors.NotFoundException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    static final String DOMAIN = "mail.example";
    static final List<String> SYSTEM_FOLDERS = List.of("Inbox", "Sent", "Drafts", "Trash", "Archive");

    private final Repositories.Users users;
    private final JdbcClient jdbc;

    public UserService(Repositories.Users users, JdbcClient jdbc) {
        this.users = users;
        this.jdbc = jdbc;
    }

    /** Creates the user, the mailbox and the system folders. A name that exists (any case) is a conflict. */
    @Transactional
    public User create(UserCreate in) {
        UserEntity entity = new UserEntity();
        entity.setUsername(in.getUsername());
        entity.setDisplayName(in.getDisplayName());
        entity.setCreatedAt(Instant.now());
        entity = users.saveAndFlush(entity);

        jdbc.sql("INSERT INTO mailbox (user_id, address) VALUES (:id, :address)")
                .param("id", entity.getId())
                .param("address", in.getUsername() + "@" + DOMAIN)
                .update();
        for (String name : SYSTEM_FOLDERS) {
            jdbc.sql("INSERT INTO folder (user_id, name, system) VALUES (:id, :name, true)")
                    .param("id", entity.getId())
                    .param("name", name)
                    .update();
        }
        return toUser(entity);
    }

    @Transactional(readOnly = true)
    public User get(long userId) {
        return toUser(users.findById(userId).orElseThrow(() -> new NotFoundException("User " + userId + " not found")));
    }

    @Transactional(readOnly = true)
    public UserPage list(int limit, String cursor) {
        long after = cursor == null ? 0 : Cursors.decodeId(cursor);
        List<UserEntity> rows = users.findByIdGreaterThanOrderById(after, Limit.of(limit + 1));
        List<User> items = new ArrayList<>();
        for (UserEntity row : rows.subList(0, Math.min(limit, rows.size()))) {
            items.add(toUser(row));
        }
        UserPage page = new UserPage();
        page.setItems(items);
        if (rows.size() > limit) {
            page.setNextCursor(Cursors.encodeId(items.get(items.size() - 1).getId()));
        }
        return page;
    }

    @Transactional
    public User update(long userId, UserUpdate in) {
        UserEntity entity = users.findById(userId).orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
        entity.setDisplayName(in.getDisplayName());
        return toUser(users.saveAndFlush(entity));
    }

    /** Deletes the user; the mailbox, the folders, the labels and the messages follow by the foreign keys. */
    @Transactional
    public void delete(long userId) {
        if (jdbc.sql("DELETE FROM app_user WHERE id = :id").param("id", userId).update() == 0) {
            throw new NotFoundException("User " + userId + " not found");
        }
    }

    @Transactional(readOnly = true)
    public Mailbox mailbox(long userId) {
        return jdbc.sql("""
                SELECT user_id, address, message_count, unread_count, used_bytes, quota_bytes
                FROM mailbox WHERE user_id = :id
                """)
                .param("id", userId)
                .query((rs, n) -> {
                    Mailbox mailbox = new Mailbox();
                    mailbox.setUserId(rs.getLong("user_id"));
                    mailbox.setAddress(rs.getString("address"));
                    mailbox.setMessageCount(rs.getLong("message_count"));
                    mailbox.setUnreadCount(rs.getLong("unread_count"));
                    mailbox.setUsedBytes(rs.getLong("used_bytes"));
                    mailbox.setQuotaBytes(rs.getLong("quota_bytes"));
                    return mailbox;
                })
                .optional()
                .orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
    }

    private static User toUser(UserEntity entity) {
        User user = new User();
        user.setId(entity.getId());
        user.setUsername(entity.getUsername());
        user.setDisplayName(entity.getDisplayName());
        user.setCreatedAt(OffsetDateTime.ofInstant(entity.getCreatedAt(), ZoneOffset.UTC));
        return user;
    }
}
