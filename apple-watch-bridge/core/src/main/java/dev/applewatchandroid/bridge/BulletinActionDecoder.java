package dev.applewatchandroid.bridge;

import java.util.Arrays;

/** Read-only native action decoding. A decoded action alone authorizes no Android effect. */
final class BulletinActionDecoder {
    enum Kind { DISMISS, REPLY, ACTION, ACKNOWLEDGE, SNOOZE, REMOVE_BULLETIN, LIGHTS_OBSERVED }
    record Action(Kind kind, String publisherId, String recordId, String sectionId,
                  String identifier, String replyText, Boolean played, String replyToken) { }

    static Action decode(int type, boolean response, byte[] payload) {
        if (response || (type != BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION
                && type != BulletinDistributorCodec.TYPE_SNOOZE_ACTION
                && type != BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION
                && type != BulletinDistributorCodec.TYPE_DISMISS_ACTION
                && type != BulletinDistributorCodec.TYPE_DID_PLAY_LIGHTS_AND_SIRENS
                && type != BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH)) return null;
        if (payload == null || payload.length > BridgeApplicationEventCodec.MAX_PAYLOAD) {
            throw new IllegalArgumentException("Invalid bulletin action size");
        }
        BulletinDistributorCodec.MessageAndTrailer split = BulletinDistributorCodec.splitTrailer(payload);
        try {
            if (split.trailer == null) throw new IllegalArgumentException("Missing valid bulletin trailer");
            if (type == BulletinDistributorCodec.TYPE_DISMISS_ACTION) {
                BulletinDistributorCodec.DismissActionRequest action = BulletinDistributorCodec.DismissActionRequest.decode(split.messagePayload);
                requireIdentity(action.publisherBulletinId, action.recordId, action.sectionId);
                return new Action(Kind.DISMISS, action.publisherBulletinId, action.recordId, action.sectionId, null, null, null, null);
            }
            if (type == BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION) {
                BulletinDistributorCodec.AcknowledgeActionRequest action;
                try {
                    action = BulletinDistributorCodec.AcknowledgeActionRequest.decode(split.messagePayload);
                } catch (BulletinDistributorCodec.MalformedActionInfoException invalidInfo) {
                    return null;
                }
                requireIdentity(action.publisherBulletinId, action.recordId, action.sectionId);
                if (action.hasActionInfo && !action.actionInfoValid) return null;
                return new Action(Kind.ACKNOWLEDGE, action.publisherBulletinId, action.recordId, action.sectionId, null, null, null, null);
            }
            if (type == BulletinDistributorCodec.TYPE_SNOOZE_ACTION) {
                BulletinDistributorCodec.SnoozeActionRequest action;
                try {
                    action = BulletinDistributorCodec.SnoozeActionRequest.decode(split.messagePayload);
                } catch (BulletinDistributorCodec.MalformedActionInfoException invalidInfo) {
                    return null;
                }
                requireIdentity(action.publisherBulletinId, action.recordId, action.sectionId);
                if (action.hasActionInfo && !action.actionInfoValid) return null;
                return new Action(Kind.SNOOZE, action.publisherBulletinId, action.recordId, action.sectionId, null, null, null, null);
            }
            if (type == BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH) {
                BulletinDistributorCodec.RemoveBulletinRequest action = BulletinDistributorCodec.RemoveBulletinRequest.decode(split.messagePayload);
                requireIdentity(action.publisherBulletinId, action.recordId, action.sectionId);
                return new Action(Kind.REMOVE_BULLETIN, action.publisherBulletinId, action.recordId, action.sectionId, null, null, null, null);
            }
            if (type == BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION) {
                BulletinDistributorCodec.SupplementaryActionRequest action;
                try {
                    action = BulletinDistributorCodec.SupplementaryActionRequest.decode(split.messagePayload);
                } catch (BulletinDistributorCodec.MalformedActionInfoException invalidInfo) {
                    return null;
                }
                requireIdentity(action.publisherBulletinId, action.recordId, action.sectionId);
                if (action.identifier == null || action.identifier.isBlank() || action.identifier.length() > 128) return null;
                if (action.hasActionInfo && !action.actionInfoValid) return null;
                if (action.replyText != null && !action.replyText.isEmpty()) {
                    return new Action(Kind.REPLY, action.publisherBulletinId, action.recordId, action.sectionId,
                            action.identifier, action.replyText, null, null);
                }
                if (action.hasTypedTextKey || isReplyOnlyIdentifier(action.identifier)) {
                    return null;
                }
                return new Action(Kind.ACTION, action.publisherBulletinId, action.recordId, action.sectionId,
                        action.identifier, null, null, null);
            }
            BulletinDistributorCodec.DidPlayLightsAndSirens action = BulletinDistributorCodec.DidPlayLightsAndSirens.decode(split.messagePayload);
            return new Action(Kind.LIGHTS_OBSERVED, action.publisherMatchId, null, action.sectionId, null, null, action.didPlay, action.replyToken);
        } finally {
            // splitTrailer may return the caller's array when the suffix is invalid.
            if (split.messagePayload != payload) Arrays.fill(split.messagePayload, (byte) 0);
        }
    }

    private static boolean isReplyOnlyIdentifier(String identifier) {
        return "reply".equals(identifier) || identifier.contains(".reply.") || identifier.endsWith(".reply");
    }

    private static void requireIdentity(String publisher, String record, String section) {
        if (publisher == null || publisher.isBlank() || publisher.length() > 128
                || section == null || section.isBlank() || section.length() > 512
                || (record != null && record.length() > 128)) {
            throw new IllegalArgumentException("Missing bulletin action identity");
        }
    }
}
