package de.seschiessl.migrationconsumer.apply;

import static de.seschiessl.migrationconsumer.apply.Events.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TransactionAssemblerTest {

    private static TransactionMarker end(long txId, Map<String, Integer> perTable) {
        return new TransactionMarker(TransactionMarker.Kind.END, txId, perTable.values().stream().mapToInt(Integer::intValue).sum(), perTable, 0);
    }

    @Test
    void aTransactionIsCompleteWhenTheCountsOfTheEndMatch() {
        TransactionAssembler assembler = new TransactionAssembler();
        assembler.add("mb.public.mailbox-0", 5, create("mailbox", 10, 2, Events.MAILBOX_1));
        TransactionMarker end = end(10, Map.of("public.mailbox", 1, "public.app_user", 1));

        assertThat(assembler.tryAssemble(end)).isNull(); // the user event has not arrived yet

        assembler.add("mb.public.app_user-2", 9, create("app_user", 10, 1, Events.USER_1));
        SourceTransaction tx = assembler.tryAssemble(end);

        assertThat(tx).isNotNull();
        // in the order of the transaction, not in the order of arrival
        assertThat(tx.events()).extracting(ChangeEvent::table).containsExactly("app_user", "mailbox");
        assertThat(assembler.bufferedEvents()).isZero();
    }

    @Test
    void eventsOfLaterTransactionsStayInTheBuffer() {
        TransactionAssembler assembler = new TransactionAssembler();
        assembler.add("mb.public.app_user-0", 1, create("app_user", 10, 1, Events.USER_1));
        assembler.add("mb.public.app_user-0", 2, create("app_user", 11, 1, Events.USER_1));

        SourceTransaction tx = assembler.tryAssemble(end(10, Map.of("public.app_user", 1)));

        assertThat(tx.events()).hasSize(1);
        assertThat(assembler.hasEventsOf(11)).isTrue();
        assertThat(assembler.bufferedEvents()).isEqualTo(1);
    }

    @Test
    void anEventThatDebeziumSentAgainCountsOnce() {
        TransactionAssembler assembler = new TransactionAssembler();
        ChangeEvent event = create("app_user", 10, 1, Events.USER_1);
        assembler.add("mb.public.app_user-0", 1, event);
        assembler.add("mb.public.app_user-0", 8, event); // sent again after a restart of Kafka Connect: same lsn

        SourceTransaction tx = assembler.tryAssemble(end(10, Map.of("public.app_user", 1)));

        assertThat(tx.events()).hasSize(1);
        assertThat(assembler.bufferedEvents()).isZero();
    }

    @Test
    void moreEventsThanTheEndCountsIsAnErrorNotAGuess() {
        TransactionAssembler assembler = new TransactionAssembler();
        assembler.add("mb.public.app_user-0", 1, create("app_user", 10, 1, Events.USER_1));
        assembler.add("mb.public.app_user-0", 2, create("app_user", 10, 2, Events.USER_1));

        assertThatThrownBy(() -> assembler.tryAssemble(end(10, Map.of("public.app_user", 1))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("does not guess");
    }

    @Test
    void eventsOfATableThatTheEndDoesNotCountAreAnError() {
        TransactionAssembler assembler = new TransactionAssembler();
        assembler.add("mb.public.app_user-0", 1, create("app_user", 10, 1, Events.USER_1));
        assembler.add("mb.public.mailbox-0", 1, create("mailbox", 10, 2, Events.MAILBOX_1));

        assertThatThrownBy(() -> assembler.tryAssemble(end(10, Map.of("public.app_user", 1))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("public.mailbox");
    }

    @Test
    void theRestartPositionIsTheFirstEventThatIsStillBuffered() {
        TransactionAssembler assembler = new TransactionAssembler();
        assembler.add("mb.public.app_user-0", 4, create("app_user", 10, 1, Events.USER_1));
        assembler.add("mb.public.app_user-0", 5, create("app_user", 11, 1, Events.USER_1));
        assembler.tryAssemble(end(10, Map.of("public.app_user", 1)));

        // the consumer has read up to offset 6 (next to read); 5 is buffered, so it must be read again after a restart
        Map<String, Long> next = assembler.nextOffsets(Map.of("mb.public.app_user-0", 6L, "mb.public.mailbox-1", 3L));

        assertThat(next).containsEntry("mb.public.app_user-0", 5L).containsEntry("mb.public.mailbox-1", 3L);
    }
}
