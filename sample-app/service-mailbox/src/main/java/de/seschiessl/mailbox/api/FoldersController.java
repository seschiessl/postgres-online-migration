package de.seschiessl.mailbox.api;

import de.seschiessl.mailbox.api.model.Folder;
import de.seschiessl.mailbox.api.model.FolderCreate;
import de.seschiessl.mailbox.api.model.FolderUpdate;
import de.seschiessl.mailbox.service.FolderService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class FoldersController implements FoldersApi {

    private final FolderService folders;

    public FoldersController(FolderService folders) {
        this.folders = folders;
    }

    @Override
    public ResponseEntity<List<Folder>> listFolders(Long userId) {
        return ResponseEntity.ok(folders.list(userId));
    }

    @Override
    public ResponseEntity<Folder> createFolder(Long userId, FolderCreate folderCreate) {
        return ResponseEntity.status(HttpStatus.CREATED).body(folders.create(userId, folderCreate));
    }

    @Override
    public ResponseEntity<Folder> renameFolder(Long userId, Long folderId, FolderUpdate folderUpdate) {
        return ResponseEntity.ok(folders.rename(userId, folderId, folderUpdate));
    }

    @Override
    public ResponseEntity<Void> deleteFolder(Long userId, Long folderId) {
        folders.delete(userId, folderId);
        return ResponseEntity.noContent().build();
    }
}
