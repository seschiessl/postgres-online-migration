package de.seschiessl.mailbox.service;

import de.seschiessl.mailbox.service.Errors.BadRequestException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;

/** Opaque cursors of the keyset pagination. */
public final class Cursors {

    private Cursors() {
    }

    /** The position after a message in the list that is sorted by time and id, newest first. */
    public record MessageCursor(Instant receivedAt, long id) {

        public String encode() {
            long micros = ChronoUnit.MICROS.between(Instant.EPOCH, receivedAt);
            return Base64.getUrlEncoder().withoutPadding().encodeToString((micros + ":" + id).getBytes(StandardCharsets.UTF_8));
        }

        public static MessageCursor decode(String cursor) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":");
                return new MessageCursor(Instant.EPOCH.plus(Long.parseLong(parts[0]), ChronoUnit.MICROS), Long.parseLong(parts[1]));
            } catch (RuntimeException e) {
                throw new BadRequestException("The cursor is invalid");
            }
        }
    }

    /** The position after a user in the list that is sorted by id. */
    public static String encodeId(long id) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Long.toString(id).getBytes(StandardCharsets.UTF_8));
    }

    public static long decodeId(String cursor) {
        try {
            return Long.parseLong(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new BadRequestException("The cursor is invalid");
        }
    }
}
