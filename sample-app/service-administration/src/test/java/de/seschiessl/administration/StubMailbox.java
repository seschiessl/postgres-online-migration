package de.seschiessl.administration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Just enough of the mailbox service for the load generator: the operations that it calls, with the answers of the contract. The
 * messages are written to a real database, so that the verification has something to find (or not).
 */
final class StubMailbox implements AutoCloseable {

    private static final Pattern MESSAGES = Pattern.compile("/api/v1/users/(\\d+)/messages");
    private static final Pattern MESSAGE = Pattern.compile("/api/v1/users/(\\d+)/messages/(\\d+)");

    final AtomicBoolean refuseWrites = new AtomicBoolean();
    final AtomicBoolean loseWrites = new AtomicBoolean();
    private final HttpServer server;
    private final JsonMapper json = JsonMapper.builder().build();
    private final String database;

    StubMailbox(String database) throws IOException {
        this.database = database;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/api/v1", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1";
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        exchange.getResponseHeaders().add("X-Database", "source");
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        try {
            Matcher message = MESSAGE.matcher(path);
            Matcher messages = MESSAGES.matcher(path);
            if (path.equals("/api/v1/users")) {
                StringBuilder items = new StringBuilder();
                for (int i = 1; i <= 8; i++) {
                    items.append(i > 1 ? "," : "").append("{\"id\":").append(i).append(",\"username\":\"user").append(i)
                            .append("\",\"displayName\":\"User\",\"createdAt\":\"2026-01-01T00:00:00Z\"}");
                }
                send(exchange, 200, "{\"items\":[" + items + "]}");
            } else if (messages.matches() && method.equals("GET")) {
                send(exchange, 200, "{\"items\":[{\"id\":1,\"folderId\":1,\"from\":\"a@b.c\",\"subject\":\"s\",\"receivedAt\":\"2026-01-01T00:00:00Z\","
                        + "\"read\":false,\"starred\":false,\"hasAttachments\":false,\"sizeBytes\":1},{\"id\":2,\"folderId\":1,\"from\":\"a@b.c\","
                        + "\"subject\":\"s\",\"receivedAt\":\"2026-01-01T00:00:00Z\",\"read\":false,\"starred\":false,\"hasAttachments\":false,\"sizeBytes\":1}]}");
            } else if (messages.matches() && method.equals("POST")) {
                create(exchange, Long.parseLong(messages.group(1)));
            } else if (message.matches() && method.equals("GET")) {
                send(exchange, 200, "{\"id\":" + message.group(2) + ",\"folderId\":1,\"from\":\"a@b.c\",\"subject\":\"s\","
                        + "\"receivedAt\":\"2026-01-01T00:00:00Z\",\"read\":false,\"starred\":false,\"hasAttachments\":false,\"sizeBytes\":1}");
            } else if (message.matches() && method.equals("PATCH")) {
                if (refuseWrites.get()) {
                    send(exchange, 503, "{\"title\":\"write freeze\"}");
                } else {
                    send(exchange, 200, "{\"id\":" + message.group(2) + "}");
                }
            } else if (message.matches() && method.equals("DELETE")) {
                if (refuseWrites.get()) {
                    send(exchange, 503, "{\"title\":\"write freeze\"}");
                } else {
                    delete(Long.parseLong(message.group(2)));
                    exchange.sendResponseHeaders(204, -1);
                }
            } else if (path.endsWith("/search") || path.endsWith("/folders")) {
                send(exchange, 200, "[]");
            } else {
                send(exchange, 404, "{\"title\":\"not found\"}");
            }
        } catch (SQLException | RuntimeException e) {
            send(exchange, 500, "{\"title\":\"" + e.getMessage().replace("\"", "'") + "\"}");
        } finally {
            exchange.close();
        }
    }

    private void create(HttpExchange exchange, long userId) throws IOException, SQLException {
        JsonNode body = json.readTree(exchange.getRequestBody().readAllBytes());
        if (refuseWrites.get()) {
            send(exchange, 503, "{\"title\":\"write freeze\"}");
            return;
        }
        long id = 0;
        if (!loseWrites.get()) {
            try (Connection connection = TestDatabases.connect(database, "mailbox", "mailbox");
                    PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO message (user_id, folder_id, sender, subject, body, client_ref) VALUES (?, ?, 'load@example.org', ?, ?, ?) RETURNING id")) {
                statement.setLong(1, userId);
                statement.setLong(2, (userId - 1) * 5 + 1);
                statement.setString(3, body.get("subject").asString());
                statement.setString(4, body.get("body").asString());
                statement.setString(5, body.get("clientRef").asString());
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    id = rows.getLong(1);
                }
            }
        } else {
            id = 9_000_000 + System.nanoTime() % 1_000_000;
        }
        send(exchange, 201, "{\"id\":" + id + ",\"folderId\":1,\"from\":\"load@example.org\",\"subject\":\"s\","
                + "\"receivedAt\":\"2026-01-01T00:00:00Z\",\"read\":false,\"starred\":false,\"hasAttachments\":false,\"sizeBytes\":1}");
    }

    private void delete(long id) throws SQLException {
        try (Connection connection = TestDatabases.connect(database, "mailbox", "mailbox");
                PreparedStatement statement = connection.prepareStatement("DELETE FROM message WHERE id = ?")) {
            statement.setLong(1, id);
            statement.executeUpdate();
        }
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
