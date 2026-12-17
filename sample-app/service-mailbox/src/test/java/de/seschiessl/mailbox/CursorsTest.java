package de.seschiessl.mailbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.seschiessl.mailbox.service.Cursors;
import de.seschiessl.mailbox.service.Cursors.MessageCursor;
import de.seschiessl.mailbox.service.Errors.BadRequestException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class CursorsTest {

    @Test
    void aMessageCursorKeepsMicrosecondsAndId() {
        Instant time = Instant.parse("2026-11-19T10:15:30.123456Z");
        MessageCursor decoded = MessageCursor.decode(new MessageCursor(time, 42).encode());
        assertThat(decoded.receivedAt()).isEqualTo(time);
        assertThat(decoded.id()).isEqualTo(42);
    }

    @Test
    void anIdCursorRoundTrips() {
        assertThat(Cursors.decodeId(Cursors.encodeId(1234567890123L))).isEqualTo(1234567890123L);
    }

    @Test
    void garbageIsABadRequest() {
        assertThatThrownBy(() -> MessageCursor.decode("not-a-cursor")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Cursors.decodeId("###")).isInstanceOf(BadRequestException.class);
    }
}
