package de.seschiessl.administration.seed;

import java.util.List;

/**
 * The words that the generated data is made of, and that the load generator searches for: a search finds what
 * the seed wrote. Plain lower case letters only: the lists are embedded in SQL.
 */
public final class Vocabulary {

    private Vocabulary() {
    }

    public static final List<String> WORDS = List.of(
            "account", "agenda", "agreement", "analysis", "announcement", "appointment", "approval", "archive", "article",
            "attachment", "audit", "balance", "booking", "breakfast", "budget", "calendar", "campaign", "catalog", "certificate",
            "change", "checklist", "client", "comment", "committee", "company", "complaint", "conference", "confirmation",
            "contract", "conversation", "customer", "deadline", "decision", "delivery", "department", "design", "document",
            "draft", "feedback", "finance", "forecast", "holiday", "invitation", "invoice", "launch", "lecture", "letter",
            "lunch", "maintenance", "manager", "meeting", "membership", "message", "milestone", "minutes", "newsletter",
            "notice", "offer", "order", "package", "payment", "personal", "planning", "policy", "presentation", "priority",
            "problem", "product", "project", "proposal", "purchase", "quarter", "question", "quotation", "receipt", "recipe",
            "reminder", "report", "request", "reservation", "resume", "review", "schedule", "security", "service", "shipment",
            "statement", "status", "subscription", "summary", "support", "survey", "task", "template", "thesis", "ticket",
            "timeline", "training", "transfer", "travel", "update", "vacation", "weekend", "workshop");

    public static final List<String> FIRST_NAMES = List.of(
            "anna", "bernd", "clara", "dieter", "elena", "felix", "greta", "hans", "ida", "jonas", "katrin", "lukas", "maria",
            "nils", "olga", "paul", "quirin", "rosa", "stefan", "tanja", "uwe", "vera", "walter", "xenia", "yannick", "zoe");

    public static final List<String> LAST_NAMES = List.of(
            "bauer", "becker", "braun", "fischer", "hoffmann", "keller", "klein", "koch", "krueger", "lang", "lehmann", "meyer",
            "neumann", "richter", "schmidt", "schneider", "schulz", "wagner", "weber", "wolf", "zimmermann");

    public static final List<String> MAILERS = List.of("MailClient 4.2", "WebMail", "Outlook 16", "Thunderbird 128", "mutt 2.2");

    public static final List<String> LABELS = List.of("work", "family", "invoices", "travel", "newsletter", "todo", "later", "important");

    /** The words as an SQL array constant. */
    public static String sqlArray(List<String> values) {
        StringBuilder sql = new StringBuilder("ARRAY[");
        for (int i = 0; i < values.size(); i++) {
            sql.append(i == 0 ? "" : ",").append('\'').append(values.get(i)).append('\'');
        }
        return sql.append(']').toString();
    }
}
