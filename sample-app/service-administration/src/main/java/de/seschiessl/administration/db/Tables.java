package de.seschiessl.administration.db;

import java.util.List;

/** The tables of the application (schema of service-mailbox), in the order that respects the foreign keys when filling them. */
public final class Tables {

    private Tables() {
    }

    public static final List<String> ALL = List.of(
            "app_user", "mailbox", "folder", "label", "message", "message_recipient", "message_label", "attachment");

    /** Tables with an identity column {@code id}. */
    public static final List<String> WITH_SEQUENCE = List.of(
            "app_user", "folder", "label", "message", "message_recipient", "attachment");
}
