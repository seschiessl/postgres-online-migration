package de.seschiessl.mailbox.api;

import de.seschiessl.mailbox.api.model.Mailbox;
import de.seschiessl.mailbox.api.model.User;
import de.seschiessl.mailbox.api.model.UserCreate;
import de.seschiessl.mailbox.api.model.UserPage;
import de.seschiessl.mailbox.api.model.UserUpdate;
import de.seschiessl.mailbox.service.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UsersController implements UsersApi {

    private final UserService users;

    public UsersController(UserService users) {
        this.users = users;
    }

    @Override
    public ResponseEntity<User> createUser(UserCreate userCreate) {
        return ResponseEntity.status(HttpStatus.CREATED).body(users.create(userCreate));
    }

    @Override
    public ResponseEntity<UserPage> listUsers(Integer limit, String cursor) {
        return ResponseEntity.ok(users.list(limit, cursor));
    }

    @Override
    public ResponseEntity<User> getUser(Long userId) {
        return ResponseEntity.ok(users.get(userId));
    }

    @Override
    public ResponseEntity<User> updateUser(Long userId, UserUpdate userUpdate) {
        return ResponseEntity.ok(users.update(userId, userUpdate));
    }

    @Override
    public ResponseEntity<Void> deleteUser(Long userId) {
        users.delete(userId);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<Mailbox> getMailbox(Long userId) {
        return ResponseEntity.ok(users.mailbox(userId));
    }
}
