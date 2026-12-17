package de.seschiessl.mailbox.domain;

import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public final class Repositories {

    private Repositories() {
    }

    public interface Users extends JpaRepository<UserEntity, Long> {
        List<UserEntity> findByIdGreaterThanOrderById(Long after, Limit limit);
    }

    public interface Folders extends JpaRepository<FolderEntity, Long> {
    }

    public interface Labels extends JpaRepository<LabelEntity, Long> {
    }

    public interface Messages extends JpaRepository<MessageEntity, Long> {
    }

    public interface Recipients extends JpaRepository<RecipientEntity, Long> {
        List<RecipientEntity> findByMessageIdOrderById(Long messageId);
    }
}
