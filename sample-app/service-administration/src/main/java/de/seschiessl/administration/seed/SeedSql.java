package de.seschiessl.administration.seed;

import java.util.List;
import java.util.Locale;

/**
 * The SQL that fills a database with generated data. The data is made inside PostgreSQL (a few statements per block of
 * users), not row by row from the application: ten gigabytes through the mailbox API or through JDBC batches would take
 * hours.
 *
 * <p>Everything is a pure function of the seed and the id of a row (a hash), so the same seed and profile give the same
 * data, ids included. The ids are written explicitly ({@code OVERRIDING SYSTEM VALUE}) and the sequences are set to the
 * highest id at the end, which is also what a restore does.
 *
 * <p>The messages are spread over the users with a Zipf distribution: the user of rank r owns the ids
 * {@code floor(M*F(r)+0.5) < id <= floor(M*F(r+1)+0.5)}, with F the cumulative distribution (a closed form), so the users
 * own contiguous ranges and a reply can point to an earlier message of the same user without looking anything up.
 */
public final class SeedSql {

    /** Folder layout per user: Inbox, Sent, Drafts, Trash, Archive (ids 1-5 of the user) and Projects with one sub-folder. */
    static final int SYSTEM_FOLDERS = 5;
    static final int RECIPIENTS_MAX = 8;
    static final String REFERENCE_TIME = "2026-01-01 00:00:00+00";

    private static final String LONG_MAX = "9223372036854775807";
    private static final int TEXT_POOL_WORDS = 200_000;
    private static final int BINARY_POOL_CHUNKS = 262_144; // 16 bytes each, 4 MiB

    private final SeedPlan plan;

    public SeedSql(SeedPlan plan) {
        this.plan = plan;
    }

    // --- building blocks ----------------------------------------------------------------------------------

    /** A pseudo-random number in [0, 1), the same for the same seed, expression and salt. */
    String rnd(String expression, String salt) {
        return "((hashtextextended((" + expression + ")::text || '" + salt + "', " + plan.seed() + "::bigint) & " + LONG_MAX
                + ") % 1000000007)::float8 / 1000000007.0";
    }

    private static String literal(double value) {
        String text = Double.toString(value);
        return value < 0 ? "(" + text + ")" : text;
    }

    /** The cumulative Zipf distribution at x, for x between 1 and users + 1. */
    String cdf(String x) {
        double n = plan.users() + 1.0;
        if (Math.abs(plan.skew() - 1.0) < 1e-9) {
            return "(ln(" + x + "::float8) / ln(" + literal(n) + "::float8))";
        }
        double e = 1.0 - plan.skew();
        return "((power(" + x + "::float8, " + literal(e) + ") - 1.0) / (power(" + literal(n) + "::float8, " + literal(e) + ") - 1.0))";
    }

    /** The highest message id of the users below the rank r (the end of the range of rank r - 1). */
    String boundary(String r) {
        return "floor(" + plan.messages() + "::float8 * " + cdf(r) + " + 0.5)::bigint";
    }

    /** The same distribution, computed in Java, only used to cut the users into blocks of about the same size. */
    public long approximateBoundary(long rank) {
        double n = plan.users() + 1.0;
        double f = Math.abs(plan.skew() - 1.0) < 1e-9
                ? Math.log(rank) / Math.log(n)
                : (Math.pow(rank, 1.0 - plan.skew()) - 1.0) / (Math.pow(n, 1.0 - plan.skew()) - 1.0);
        return Math.round(plan.messages() * f);
    }

    // --- pools (per connection, temporary: not logged, not replicated) --------------------------------------

    /**
     * The pools are stored without compression ({@code STORAGE EXTERNAL}) and as bytea (the vocabulary is ASCII): then {@code substr}
     * reads exactly the slice that it needs. On text it would decompress the pool and count characters up to the start of the slice
     * for every row, which is slower by a factor of a thousand. They are dropped and made again for every run, so that a connection
     * that is used again cannot bring the pools of another seed.
     */
    public List<String> pools() {
        return List.of(
                "DROP TABLE IF EXISTS pg_temp.seed_text",
                "CREATE TEMP TABLE seed_text (t bytea STORAGE EXTERNAL NOT NULL, len int NOT NULL)",
                "INSERT INTO seed_text SELECT convert_to(t, 'UTF8'), length(t) FROM (SELECT string_agg((" + Vocabulary.sqlArray(Vocabulary.WORDS)
                        + ")[1 + ((hashtextextended(i::text, " + plan.seed() + "::bigint) & " + LONG_MAX + ") % " + Vocabulary.WORDS.size()
                        + ")], ' ' ORDER BY i) AS t FROM generate_series(1, " + TEXT_POOL_WORDS + ") i) p",
                "DROP TABLE IF EXISTS pg_temp.seed_bin",
                "CREATE TEMP TABLE seed_bin (b bytea STORAGE EXTERNAL NOT NULL, len int NOT NULL)",
                "INSERT INTO seed_bin SELECT b, length(b) FROM (SELECT string_agg(uuid_send(md5(i::text || '"
                        + plan.seed() + "')::uuid), ''::bytea ORDER BY i) AS b FROM generate_series(1, " + BINARY_POOL_CHUNKS + ") i) p",
                "ANALYZE seed_text",
                "ANALYZE seed_bin");
    }

    // --- the base data: users, mailboxes, folders, labels -------------------------------------------------

    public List<String> base() {
        String names = "(" + Vocabulary.sqlArray(Vocabulary.FIRST_NAMES) + ")[1 + ((hashtextextended(g::text, " + plan.seed() + "::bigint) & "
                + LONG_MAX + ") % " + Vocabulary.FIRST_NAMES.size() + ")]";
        String lastNames = "(" + Vocabulary.sqlArray(Vocabulary.LAST_NAMES) + ")[1 + ((hashtextextended(g::text || 'l', " + plan.seed() + "::bigint) & "
                + LONG_MAX + ") % " + Vocabulary.LAST_NAMES.size() + ")]";
        return List.of(
                "INSERT INTO app_user (id, username, display_name, created_at) OVERRIDING SYSTEM VALUE "
                        + "SELECT g, 'user' || lpad(g::text, 8, '0'), initcap(" + names + " || ' ' || " + lastNames + "), '" + REFERENCE_TIME
                        + "'::timestamptz - make_interval(secs => floor(" + rnd("g", "cu") + " * 63072000)) FROM generate_series(1, " + plan.users() + ") g",

                "INSERT INTO mailbox (user_id, address) SELECT id, username || '@mail.example' FROM app_user",

                // Inbox .. Archive, then Projects and its sub-folder 2026 (a foreign key of the table to itself).
                "INSERT INTO folder (id, user_id, parent_id, name, system) OVERRIDING SYSTEM VALUE "
                        + "SELECT (u.id - 1) * " + SYSTEM_FOLDERS + " + f.k, u.id, NULL, f.name, true FROM app_user u "
                        + "CROSS JOIN (VALUES (1, 'Inbox'), (2, 'Sent'), (3, 'Drafts'), (4, 'Trash'), (5, 'Archive')) f(k, name)",
                "INSERT INTO folder (id, user_id, parent_id, name, system) OVERRIDING SYSTEM VALUE "
                        + "SELECT " + (long) plan.users() * SYSTEM_FOLDERS + " + (u.id - 1) * 2 + 1, u.id, NULL, 'Projects', false FROM app_user u",
                "INSERT INTO folder (id, user_id, parent_id, name, system) OVERRIDING SYSTEM VALUE "
                        + "SELECT " + (long) plan.users() * SYSTEM_FOLDERS + " + (u.id - 1) * 2 + 2, u.id, "
                        + (long) plan.users() * SYSTEM_FOLDERS + " + (u.id - 1) * 2 + 1, '2026', false FROM app_user u",

                "INSERT INTO label (id, user_id, name, color) OVERRIDING SYSTEM VALUE "
                        + "SELECT (u.id - 1) * " + plan.labelsPerUser() + " + l.k, u.id, (" + Vocabulary.sqlArray(Vocabulary.LABELS) + ")[l.k], '#336699' "
                        + "FROM app_user u CROSS JOIN generate_series(1, " + plan.labelsPerUser() + ") l(k)");
    }

    // --- the messages of a block of users ---------------------------------------------------------------

    /** The ids of the messages of the users r1 to r2: (low, high], as one row with the columns low and high. */
    public String bounds(long r1, long r2) {
        return "SELECT " + boundary(r1 + "") + " AS low, " + boundary((r2 + 1) + "") + " AS high";
    }

    private String bodyLength(String id) {
        return "(" + plan.bodyMin() + " + floor(power(" + rnd(id, "bl") + ", 2) * " + (plan.bodyMax() - plan.bodyMin()) + ")::int)";
    }

    private String hasAttachment(String id) {
        return "(" + rnd(id, "at") + " < " + plan.attachmentShare() + ")";
    }

    private String attachmentLength(String id) {
        return "(" + plan.attachmentMin() + " + floor(" + rnd(id, "al") + " * " + (plan.attachmentMax() - plan.attachmentMin()) + ")::int)";
    }

    /** The messages of the users r1 to r2, with the text, the sender, the headers, the reply to an earlier message. */
    public String messages(long r1, long r2) {
        String sender = "'user' || floor(" + rnd("d.id", "se") + " * 100000)::int || '@example.org'";
        String folder = "CASE "
                + "WHEN d.f < 0.55 THEN (d.user_id - 1) * " + SYSTEM_FOLDERS + " + 1 "
                + "WHEN d.f < 0.70 THEN (d.user_id - 1) * " + SYSTEM_FOLDERS + " + 2 "
                + "WHEN d.f < 0.80 THEN (d.user_id - 1) * " + SYSTEM_FOLDERS + " + 5 "
                + "WHEN d.f < 0.85 THEN (d.user_id - 1) * " + SYSTEM_FOLDERS + " + 4 "
                + "WHEN d.f < 0.88 THEN (d.user_id - 1) * " + SYSTEM_FOLDERS + " + 3 "
                + "WHEN d.f < 0.94 THEN " + (long) plan.users() * SYSTEM_FOLDERS + " + (d.user_id - 1) * 2 + 1 "
                + "ELSE " + (long) plan.users() * SYSTEM_FOLDERS + " + (d.user_id - 1) * 2 + 2 END";
        String reply = "CASE WHEN d.k > 1 AND " + rnd("d.id", "rp") + " < " + plan.replyShare()
                + " THEN d.user_start + 1 + floor(" + rnd("d.id", "rt") + " * (d.k - 1))::bigint END";
        return "WITH ranks AS ("
                + " SELECT r::bigint AS user_id, " + boundary("r") + " AS s, " + boundary("r + 1") + " AS e FROM generate_series(" + r1 + ", " + r2 + ") r"
                + "), msgs AS ("
                + " SELECT r.user_id, r.s AS user_start, (r.s + k)::bigint AS id, k FROM ranks r CROSS JOIN LATERAL generate_series(1, (r.e - r.s)::int) k"
                + "), d AS ("
                + " SELECT m.*, " + rnd("m.id", "fo") + " AS f, " + bodyLength("m.id") + " AS bl,"
                + "  trim(initcap(convert_from(substr(t.t, 1 + floor(" + rnd("m.id", "so") + " * (t.len - 80))::int, 20 + floor(" + rnd("m.id", "sl") + " * 50)::int), 'UTF8'))) AS subject,"
                + "  convert_from(substr(t.t, 1 + floor(" + rnd("m.id", "bo") + " * (t.len - " + plan.bodyMax() + "))::int, " + bodyLength("m.id") + "), 'UTF8') AS body"
                + " FROM msgs m CROSS JOIN seed_text t"
                + ") INSERT INTO message (id, user_id, folder_id, in_reply_to, sender, subject, snippet, body, headers, received_at, is_read, is_starred, "
                + "has_attachments, size_bytes) OVERRIDING SYSTEM VALUE "
                + "SELECT d.id, d.user_id, " + folder + ", " + reply + ", " + sender + ", d.subject, left(d.body, 160), d.body, "
                + "jsonb_build_object('Message-ID', '<' || d.id || '@mail.example>', 'X-Mailer', (" + Vocabulary.sqlArray(Vocabulary.MAILERS) + ")[1 + floor("
                + rnd("d.id", "ml") + " * " + Vocabulary.MAILERS.size() + ")::int]), "
                + "'" + REFERENCE_TIME + "'::timestamptz - make_interval(secs => floor(" + rnd("d.id", "rc") + " * 63072000)), "
                + rnd("d.id", "rd") + " < 0.7, " + rnd("d.id", "st") + " < 0.05, " + hasAttachment("d.id") + ", "
                + "d.bl + length(d.subject) + CASE WHEN " + hasAttachment("d.id") + " THEN " + attachmentLength("d.id") + " ELSE 0 END "
                + "FROM d ORDER BY d.id";
    }

    /** One to a few recipients per message, kinds to, cc and bcc. */
    public String recipients(long low, long high) {
        String count = "LEAST(" + RECIPIENTS_MAX + ", 1 + floor(" + rnd("m.id", "nr") + " * (2 * " + plan.recipientsMean() + " - 1))::int)";
        String roll = rnd("m.id::text || '-' || j", "kd");
        return "INSERT INTO message_recipient (id, message_id, address, display_name, kind) OVERRIDING SYSTEM VALUE "
                + "SELECT (m.id - 1) * " + RECIPIENTS_MAX + " + j, m.id, 'user' || floor(" + rnd("m.id::text || '-' || j", "ra") + " * 100000)::int || '@example.org', "
                + "CASE WHEN j = 1 THEN initcap('" + Vocabulary.FIRST_NAMES.get(0) + "') END, "
                + "(CASE WHEN j = 1 THEN 'to' WHEN " + roll + " < 0.3 THEN 'cc' WHEN " + roll + " < 0.4 THEN 'bcc' ELSE 'to' END)::recipient_kind "
                + "FROM generate_series(" + (low + 1) + ", " + high + ") m(id) CROSS JOIN LATERAL generate_series(1, " + count + ") j";
    }

    /** The attachments of the messages that have one: incompressible content cut from a pool of 4 MiB. */
    public String attachments(long low, long high) {
        return "INSERT INTO attachment (id, message_id, filename, content_type, size_bytes, content) OVERRIDING SYSTEM VALUE "
                + "SELECT m.id, m.id, 'file-' || m.id || '.bin', 'application/octet-stream', " + attachmentLength("m.id") + ", "
                + "substr(b.b, 1 + floor(" + rnd("m.id", "ao") + " * (b.len - " + plan.attachmentMax() + "))::int, " + attachmentLength("m.id") + ") "
                + "FROM generate_series(" + (low + 1) + ", " + high + ") m(id) CROSS JOIN seed_bin b WHERE " + hasAttachment("m.id");
    }

    /** About a third of the messages get one of the labels of their user. */
    public String labelLinks(long low, long high) {
        if (plan.labelsPerUser() == 0) {
            return null;
        }
        return "INSERT INTO message_label (message_id, label_id) SELECT m.id, (m.user_id - 1) * " + plan.labelsPerUser() + " + 1 + floor("
                + rnd("m.id", "lb") + " * " + plan.labelsPerUser() + ")::bigint FROM message m WHERE m.id > " + low + " AND m.id <= " + high
                + " AND " + rnd("m.id", "ll") + " < 0.33";
    }

    // --- at the end ------------------------------------------------------------------------------------------

    /** The counters of the mailbox, as the service would have kept them, and the sequences behind the highest ids. */
    public List<String> finish() {
        return List.of(
                "UPDATE mailbox mb SET message_count = a.c, used_bytes = a.b, unread_count = a.u FROM ("
                        + "SELECT user_id, count(*) AS c, sum(size_bytes) AS b, count(*) FILTER (WHERE NOT is_read) AS u FROM message GROUP BY user_id) a "
                        + "WHERE a.user_id = mb.user_id",
                sequence("app_user"), sequence("folder"), sequence("label"), sequence("message"), sequence("message_recipient"), sequence("attachment"),
                "ANALYZE");
    }

    /** The identity sequence of the table at its highest id (at 1, unused, for an empty table). */
    static String sequence(String table) {
        return "SELECT setval(pg_get_serial_sequence('" + table + "', 'id'), coalesce(max(id), 1), max(id) IS NOT NULL) FROM " + table;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "SeedSql(%s)", plan);
    }
}
