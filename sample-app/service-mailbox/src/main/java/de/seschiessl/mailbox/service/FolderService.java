package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.api.model.Folder;
import de.seschiessl.mailbox.api.model.FolderCreate;
import de.seschiessl.mailbox.api.model.FolderUpdate;
import de.seschiessl.mailbox.domain.FolderEntity;
import de.seschiessl.mailbox.domain.Repositories;
import de.seschiessl.mailbox.service.Errors.BadRequestException;
import de.seschiessl.mailbox.service.Errors.ConflictException;
import de.seschiessl.mailbox.service.Errors.NotFoundException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FolderService {

    private final Repositories.Folders folders;
    private final JdbcClient jdbc;
    private final Access access;

    public FolderService(Repositories.Folders folders, JdbcClient jdbc, Access access) {
        this.folders = folders;
        this.jdbc = jdbc;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public List<Folder> list(long userId) {
        access.requireMailbox(userId);
        return jdbc.sql("""
                SELECT f.id, f.name, f.parent_id, f.system,
                       (SELECT count(*) FROM message m WHERE m.folder_id = f.id) AS message_count
                FROM folder f WHERE f.user_id = :userId ORDER BY f.id
                """)
                .param("userId", userId)
                .query((rs, n) -> {
                    Folder folder = new Folder();
                    folder.setId(rs.getLong("id"));
                    folder.setName(rs.getString("name"));
                    long parent = rs.getLong("parent_id");
                    folder.setParentId(rs.wasNull() ? null : parent);
                    folder.setSystem(rs.getBoolean("system"));
                    folder.setMessageCount(rs.getLong("message_count"));
                    return folder;
                })
                .list();
    }

    @Transactional
    public Folder create(long userId, FolderCreate in) {
        access.requireMailbox(userId);
        if (in.getParentId() != null) {
            access.requireFolder(userId, in.getParentId());
        }
        FolderEntity entity = new FolderEntity();
        entity.setUserId(userId);
        entity.setParentId(in.getParentId());
        entity.setName(in.getName());
        entity.setSystem(false);
        return toFolder(folders.saveAndFlush(entity), 0);
    }

    @Transactional
    public Folder rename(long userId, long folderId, FolderUpdate in) {
        access.requireMailbox(userId);
        FolderEntity entity = owned(userId, folderId);
        if (entity.isSystem()) {
            throw new ConflictException("A system folder cannot be renamed");
        }
        entity.setName(in.getName());
        entity = folders.saveAndFlush(entity);
        long count = jdbc.sql("SELECT count(*) FROM message WHERE folder_id = :id").param("id", folderId).query(Long.class).single();
        return toFolder(entity, count);
    }

    /** Deletes the folder with its sub-folders and messages, and corrects the counters of the mailbox. */
    @Transactional
    public void delete(long userId, long folderId) {
        access.requireMailbox(userId);
        FolderEntity entity = owned(userId, folderId);
        if (entity.isSystem()) {
            throw new ConflictException("A system folder cannot be deleted");
        }
        var removed = jdbc.sql("""
                WITH RECURSIVE subtree AS (
                    SELECT id FROM folder WHERE id = :id
                    UNION ALL
                    SELECT c.id FROM folder c JOIN subtree s ON c.parent_id = s.id
                )
                SELECT count(*) AS messages,
                       coalesce(sum(size_bytes), 0) AS bytes,
                       count(*) FILTER (WHERE NOT is_read) AS unread
                FROM message WHERE folder_id IN (SELECT id FROM subtree)
                """)
                .param("id", folderId)
                .query((rs, n) -> new long[] {rs.getLong("messages"), rs.getLong("bytes"), rs.getLong("unread")})
                .single();
        folders.delete(entity);
        folders.flush();
        access.adjustCounters(userId, -removed[0], -removed[1], -removed[2]);
    }

    private FolderEntity owned(long userId, long folderId) {
        FolderEntity entity = folders.findById(folderId)
                .orElseThrow(() -> new NotFoundException("Folder " + folderId + " not found"));
        if (!entity.getUserId().equals(userId)) {
            throw new NotFoundException("Folder " + folderId + " not found");
        }
        return entity;
    }

    private static Folder toFolder(FolderEntity entity, long messageCount) {
        Folder folder = new Folder();
        folder.setId(entity.getId());
        folder.setName(entity.getName());
        folder.setParentId(entity.getParentId());
        folder.setSystem(entity.isSystem());
        folder.setMessageCount(messageCount);
        return folder;
    }

    static void rejectBlank(String name) {
        if (name == null || name.isBlank()) {
            throw new BadRequestException("The name must not be empty");
        }
    }
}
