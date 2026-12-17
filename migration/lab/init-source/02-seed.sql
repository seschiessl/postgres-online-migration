-- A small data set with the same shapes as the real one: self references (folder, message), cascades, a composite
-- key (message_label), citext, an enum, jsonb, bytea.
INSERT INTO app_user (username, display_name) SELECT 'user' || g, 'User ' || g FROM generate_series(1, 50) g;
INSERT INTO mailbox (user_id, address) SELECT id, username || '@example.test' FROM app_user;
INSERT INTO folder (user_id, name, system) SELECT user_id, n, true FROM mailbox, (VALUES ('Inbox'), ('Sent'), ('Trash')) f (n);
INSERT INTO folder (user_id, parent_id, name) SELECT user_id, id, 'Sub' FROM folder WHERE name = 'Inbox';
INSERT INTO label (user_id, name, color) SELECT user_id, 'L' || n, '#ffffff' FROM mailbox, generate_series(1, 3) n;
INSERT INTO message (user_id, folder_id, sender, subject, body, headers, client_ref, has_attachments, size_bytes)
SELECT f.user_id, f.id, 'sender' || (g % 7) || '@example.test', 'Subject ' || g, repeat('body ', 50),
       jsonb_build_object('x', g, 'list', jsonb_build_array(1, 2, 3)), 'ref' || f.id || '-' || g, (g % 10 = 0), 300
FROM folder f, generate_series(1, 20) g WHERE f.name IN ('Inbox', 'Sent');
UPDATE message m SET in_reply_to = (SELECT min(x.id) FROM message x WHERE x.folder_id = m.folder_id AND x.id < m.id) WHERE m.id % 3 = 0;
INSERT INTO message_recipient (message_id, address, kind) SELECT id, 'rcpt@example.test', 'to'::recipient_kind FROM message;
INSERT INTO message_label (message_id, label_id) SELECT m.id, l.id FROM message m JOIN label l ON l.user_id = m.user_id AND l.name = 'L1' WHERE m.id % 2 = 0;
INSERT INTO attachment (message_id, filename, content_type, size_bytes, content)
SELECT id, 'a.bin', 'application/octet-stream', 1024, decode(repeat('ab', 512), 'hex') FROM message WHERE has_attachments;
