package de.seschiessl.administration.seed;

import de.seschiessl.administration.api.model.Range;
import de.seschiessl.administration.api.model.SeedProfile;
import de.seschiessl.administration.api.model.SeedRequest;
import de.seschiessl.administration.db.Errors.BadRequestException;

/**
 * What a seed run writes, with the defaults filled in and the limits checked. Everything is a number: the SQL
 * of {@link SeedSql} embeds these values as literals, so nothing from a request ever becomes SQL text.
 */
public record SeedPlan(
        long seed,
        int users,
        long messages,
        double skew,
        long bodyMin,
        long bodyMax,
        double recipientsMean,
        double attachmentShare,
        long attachmentMin,
        long attachmentMax,
        double replyShare,
        int labelsPerUser,
        Long stopAtSizeBytes) {

    /** Limits of the pools that the bodies and the attachments are cut from. */
    public static final long MAX_BODY_BYTES = 500_000;
    public static final long MAX_ATTACHMENT_BYTES = 4_000_000;

    public static SeedPlan of(SeedRequest request) {
        SeedProfile profile = request.getProfile();
        Range body = profile.getBodyBytes();
        Range attachment = profile.getAttachmentBytes();

        long bodyMin = body == null ? 500 : body.getMin();
        long bodyMax = body == null ? 8_000 : body.getMax();
        long attachmentMin = attachment == null ? 5_000 : attachment.getMin();
        long attachmentMax = attachment == null ? 500_000 : attachment.getMax();
        double recipients = number(profile.getRecipientsPerMessage(), 2.5);
        int labels = profile.getLabelsPerUser() == null ? 5 : profile.getLabelsPerUser();

        if (bodyMin < 1 || bodyMax < bodyMin || bodyMax > MAX_BODY_BYTES) {
            throw new BadRequestException("bodyBytes needs 1 <= min <= max <= " + MAX_BODY_BYTES);
        }
        if (attachmentMin < 1 || attachmentMax < attachmentMin || attachmentMax > MAX_ATTACHMENT_BYTES) {
            throw new BadRequestException("attachmentBytes needs 1 <= min <= max <= " + MAX_ATTACHMENT_BYTES);
        }
        if (recipients < 1 || recipients > 4.5) {
            throw new BadRequestException("recipientsPerMessage needs 1 <= value <= 4.5");
        }
        if (labels < 0 || labels > Vocabulary.LABELS.size()) {
            throw new BadRequestException("labelsPerUser needs 0 <= value <= " + Vocabulary.LABELS.size());
        }
        double skew = number(profile.getSkew(), 0.8);
        if (skew < 0 || skew > 3) {
            throw new BadRequestException("skew needs 0 <= value <= 3");
        }
        long messages = Math.round(profile.getUsers() * number(profile.getMeanMessagesPerUser(), 0));
        if (messages > 1_000_000_000L) {
            throw new BadRequestException("users * meanMessagesPerUser must stay below one billion");
        }
        return new SeedPlan(
                request.getSeed() == null ? 1 : request.getSeed(),
                profile.getUsers(),
                messages,
                skew,
                bodyMin, bodyMax,
                recipients,
                number(profile.getAttachmentShare(), 0.1),
                attachmentMin, attachmentMax,
                number(profile.getReplyShare(), 0.3),
                labels,
                request.getStopAtSizeBytes());
    }

    private static double number(java.math.BigDecimal value, double fallback) {
        return value == null ? fallback : value.doubleValue();
    }
}
