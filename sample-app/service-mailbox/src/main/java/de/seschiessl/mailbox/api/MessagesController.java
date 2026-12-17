package de.seschiessl.mailbox.api;

import de.seschiessl.mailbox.api.model.Message;
import de.seschiessl.mailbox.api.model.MessageCreate;
import de.seschiessl.mailbox.api.model.MessagePage;
import de.seschiessl.mailbox.api.model.MessageSummary;
import de.seschiessl.mailbox.api.model.MessageUpdate;
import de.seschiessl.mailbox.service.MessageService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MessagesController implements MessagesApi {

    private final MessageService messages;

    public MessagesController(MessageService messages) {
        this.messages = messages;
    }

    @Override
    public ResponseEntity<Message> createMessage(Long userId, MessageCreate messageCreate) {
        return ResponseEntity.status(HttpStatus.CREATED).body(messages.create(userId, messageCreate));
    }

    @Override
    public ResponseEntity<MessagePage> listMessages(Long userId, Integer limit, String cursor, Long folderId, Long labelId,
                                                    Boolean unread) {
        return ResponseEntity.ok(messages.list(userId, limit, cursor, folderId, labelId, unread));
    }

    @Override
    public ResponseEntity<List<MessageSummary>> searchMessages(Long userId, String q, Integer limit) {
        return ResponseEntity.ok(messages.search(userId, q, limit));
    }

    @Override
    public ResponseEntity<Message> getMessage(Long userId, Long messageId) {
        return ResponseEntity.ok(messages.get(userId, messageId));
    }

    @Override
    public ResponseEntity<Message> updateMessage(Long userId, Long messageId, MessageUpdate messageUpdate) {
        return ResponseEntity.ok(messages.update(userId, messageId, messageUpdate));
    }

    @Override
    public ResponseEntity<Void> deleteMessage(Long userId, Long messageId) {
        messages.delete(userId, messageId);
        return ResponseEntity.noContent().build();
    }
}
