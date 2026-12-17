package de.seschiessl.mailbox.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param databaseRole the role of the database of this instance (for example {@code source} or {@code target}),
 *                     sent in the header {@code X-Database} of every answer
 */
@ConfigurationProperties("mailbox")
public record MailboxProperties(@DefaultValue("source") String databaseRole) {
}
