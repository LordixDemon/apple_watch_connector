package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Protocol codec for Apple Bulletin Distributor (Notification Relay) service:
 * {@code com.apple.private.alloy.bulletindistributor}.
 *
 * <p>Handles mirrored notifications, dismissals, haptic play confirmations,
 * and user replies sent from the Apple Watch.</p>
 */
public final class BulletinDistributorCodec {
    public static final String SERVICE =
            IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE;
    public static final String SETTINGS_SERVICE =
            IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE;

    public static final int TYPE_ADD_BULLETIN = 1;
    public static final int TYPE_REMOVE_BULLETIN = 2;
    public static final int TYPE_ADD_SUMMARY = 3;
    public static final int TYPE_CANCEL_BULLETIN = 4;
    public static final int TYPE_ACKNOWLEDGE_ACTION = 5;
    public static final int TYPE_SNOOZE_ACTION = 6;
    public static final int TYPE_SUPPLEMENTARY_ACTION = 7;
    public static final int TYPE_DISMISS_ACTION = 8;
    public static final int TYPE_ACK_INITIAL_SEQUENCE = 12;
    public static final int TYPE_SET_SECTION_INFO = 13;
    public static final int TYPE_DID_PLAY_LIGHTS_AND_SIRENS = 9;
    public static final int TYPE_SET_SECTION_SUBTYPE_ICON = 14;
    public static final int UPDATE_TYPE_ADD = 0;
    public static final int UPDATE_TYPE_MODIFY = 1;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LENGTH_DELIMITED = 2;
    private static final int WIRE_FIXED32 = 5;
    private static final int MAX_PAYLOAD_LENGTH = 1024 * 1024;
    private static final int MAX_STRING_LENGTH = 64 * 1024;

    private BulletinDistributorCodec() {
    }

    public record InitialSequenceAck(Boolean assertion, UUID sessionId, Integer state) {
        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (assertion != null) { writeTag(out, 1, WIRE_VARINT); writeVarint(out, assertion ? 1 : 0); }
            if (sessionId != null) {
                byte[] id = ByteBuffer.allocate(16).putLong(sessionId.getMostSignificantBits())
                        .putLong(sessionId.getLeastSignificantBits()).array();
                writeBytesField(out, 2, id);
            }
            if (state != null) { writeTag(out, 3, WIRE_VARINT); writeVarint(out, state); }
            return out.toByteArray();
        }
        public static InitialSequenceAck decode(byte[] bytes) {
            Reader reader = new Reader(bytes);
            Boolean assertion = null; UUID session = null; Integer state = null;
            int seen = 0;
            while (reader.hasRemaining()) {
                int tag = reader.readTag(), field = tag >>> 3;
                if (field >= 1 && field <= 3) {
                    if ((seen & (1 << field)) != 0) throw new IllegalArgumentException("Duplicate ACK field");
                    seen |= 1 << field;
                }
                switch (field) {
                    case 1 -> {
                        long value = reader.readVarint();
                        if (value != 0 && value != 1) throw new IllegalArgumentException("Invalid assert flag");
                        assertion = value == 1;
                    }
                    case 2 -> {
                        byte[] value = reader.readBytes();
                        try {
                            if (value.length != 16) throw new IllegalArgumentException("Invalid ACK UUID");
                            ByteBuffer id = ByteBuffer.wrap(value);
                            session = new UUID(id.getLong(), id.getLong());
                        } finally { Arrays.fill(value, (byte) 0); }
                    }
                    case 3 -> {
                        long value = reader.readVarint();
                        if (value < 0 || value > 2) throw new IllegalArgumentException("Invalid ACK state");
                        state = (int) value;
                    }
                    default -> reader.skipField(tag);
                }
            }
            return new InitialSequenceAck(assertion, session, state);
        }
    }

    /** BLTPBAction/Appearance native supplementary button action, encoded as Bulletin field 9. */
    public record SupplementaryAction(String identifier, String title, boolean destructive) {
        public byte[] encode() {
            if (identifier == null || identifier.isBlank() || identifier.length() > 128
                    || title == null || title.isBlank() || title.length() > 256) {
                throw new IllegalArgumentException("Invalid supplementary action");
            }
            ByteArrayOutputStream appearance = new ByteArrayOutputStream();
            writeStringField(appearance, 1, title);
            if (destructive) {
                writeTag(appearance, 3, WIRE_VARINT);
                writeVarint(appearance, 1);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeStringField(out, 1, identifier);
            writeBytesField(out, 2, appearance.toByteArray());
            writeTag(out, 3, WIRE_VARINT); writeVarint(out, 1); // background activation
            writeTag(out, 5, WIRE_VARINT); writeVarint(out, 0); // default behavior
            return out.toByteArray();
        }
    }

    /** BLTPBAction/Appearance native text-input action, encoded as Bulletin field9. */
    public record TextInputAction(String identifier, String title, String sendTitle) {
        public TextInputAction(String identifier, String title) {
            this(identifier, title, "Send");
        }
        public byte[] encode() {
            if (identifier == null || identifier.isBlank() || identifier.length() > 128
                    || title == null || title.length() > 256
                    || sendTitle == null || sendTitle.length() > 256) throw new IllegalArgumentException("Invalid action");
            ByteArrayOutputStream appearance = new ByteArrayOutputStream();
            writeStringField(appearance, 1, title);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeStringField(out, 1, identifier);
            writeBytesField(out, 2, appearance.toByteArray());
            writeTag(out, 3, WIRE_VARINT); writeVarint(out, 1); // background activation
            writeTag(out, 5, WIRE_VARINT); writeVarint(out, 1); // text-input behavior
            byte[] params = AppleBinaryPropertyList.encode(Map.of(
                    "UNNotificationActionTextInputPlaceholder", "",
                    "UNNotificationActionTextInputButtonTitle", sendTitle));
            try { writeBytesField(out, 6, params); }
            finally { Arrays.fill(params, (byte) 0); }
            return out.toByteArray();
        }
    }

    public static final class Bulletin {
        public final String bulletinId;
        public final String sectionId;
        public final String sectionDisplayName;
        public final String title;
        public final String subtitle;
        public final String messageTitle;
        public final String publisherBulletinId;
        public final String recordId;
        public final String replyToken;
        public final boolean includesSound;
        public final int soundAlertType;
        public final long timestampMs;
        private byte[] image;
        private TextInputAction textInputAction;
        private final List<SupplementaryAction> supplementaryActions = new ArrayList<>();
        private int feed = 59;
        private int sectionSubtype = 2;
        private boolean turnsOnDisplay;

        public Bulletin withImage(byte[] bytes) {
            if (bytes == null || bytes.length < 8 || bytes.length > 65_536
                    || !(bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8
                    || bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'))
                throw new IllegalArgumentException("Invalid bulletin image");
            image = bytes.clone();
            return this;
        }

        public byte[] image() { return image == null ? null : image.clone(); }

        public Bulletin withTextInputAction(TextInputAction action) {
            this.textInputAction = action;
            return this;
        }

        public TextInputAction textInputAction() {
            return textInputAction;
        }

        public Bulletin addSupplementaryAction(SupplementaryAction action) {
            if (action != null) this.supplementaryActions.add(action);
            return this;
        }

        public List<SupplementaryAction> supplementaryActions() {
            return List.copyOf(supplementaryActions);
        }

        public boolean turnsOnDisplay() {
            return turnsOnDisplay;
        }

        public Bulletin withTurnsOnDisplay(boolean turnsOnDisplay) {
            this.turnsOnDisplay = turnsOnDisplay;
            return this;
        }

        public int feed() {
            return feed;
        }

        public Bulletin withFeed(int feed) {
            this.feed = feed;
            return this;
        }

        public int sectionSubtype() {
            return sectionSubtype;
        }

        public Bulletin withSectionSubtype(int sectionSubtype) {
            this.sectionSubtype = sectionSubtype;
            return this;
        }

        public Bulletin(
                String bulletinId,
                String sectionId,
                String sectionDisplayName,
                String title,
                String subtitle,
                String messageTitle,
                String publisherBulletinId,
                String recordId,
                String replyToken,
                boolean includesSound,
                int soundAlertType,
                long timestampMs) {
            this.bulletinId = bulletinId != null ? bulletinId : UUID.randomUUID().toString();
            this.sectionId = sectionId != null ? sectionId : "com.apple.MobileSMS";
            this.sectionDisplayName = sectionDisplayName != null ? sectionDisplayName : "Messages";
            this.title = title != null ? title : "";
            this.subtitle = subtitle;
            this.messageTitle = messageTitle != null ? messageTitle : "";
            this.publisherBulletinId = publisherBulletinId != null ? publisherBulletinId : this.bulletinId;
            this.recordId = recordId != null ? recordId : this.bulletinId;
            this.replyToken = replyToken;
            this.includesSound = includesSound;
            this.soundAlertType = soundAlertType;
            this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
            this.turnsOnDisplay = includesSound;
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (bulletinId != null) writeStringField(out, 1, bulletinId);
            if (sectionId != null) writeStringField(out, 2, sectionId);
            if (sectionDisplayName != null) writeStringField(out, 3, sectionDisplayName);
            if (title != null) writeStringField(out, 4, title);
            if (subtitle != null) writeStringField(out, 5, subtitle);
            if (messageTitle != null) writeStringField(out, 6, messageTitle);

            // Field 7: Date (seconds since 1970 verified in BLTRemoteCompanionServer)
            writeTag(out, 7, WIRE_FIXED64);
            writeFixed64(out, Double.doubleToRawLongBits(timestampMs / 1000.0));
            // iOS17 BLTPBBulletin: inline image8, attachmentType27=image1,
            // containsUpdatedAttachment28. This is the native legacy data path.
            if (image != null) {
                writeBytesField(out, 8, image);
                writeTag(out, 27, WIRE_VARINT); writeVarint(out, 1);
                writeTag(out, 28, WIRE_VARINT); writeVarint(out, 1);
            }
            if (textInputAction != null) writeBytesField(out, 9, textInputAction.encode());
            for (SupplementaryAction action : supplementaryActions) {
                writeBytesField(out, 9, action.encode());
            }

            // Field 0x0a (10): Feed (59 default)
            writeTag(out, 10, WIRE_VARINT);
            writeVarint(out, feed);

            if (recordId != null) writeStringField(out, 12, recordId);
            if (publisherBulletinId != null) writeStringField(out, 13, publisherBulletinId);

            // Field 0x0f (15): SectionSubtype (2)
            writeTag(out, 15, WIRE_VARINT);
            writeVarint(out, sectionSubtype);

            // Field 0x13 (19): IncludesSound
            writeTag(out, 19, WIRE_VARINT);
            writeVarint(out, includesSound ? 1 : 0);

            // Field 0x18 (24): SoundAlertType
            writeTag(out, 24, WIRE_VARINT);
            writeVarint(out, soundAlertType);

            // Field 0x1e (30): turnsOnDisplay
            writeTag(out, 30, WIRE_VARINT);
            writeVarint(out, turnsOnDisplay ? 1 : 0);

            if (replyToken != null) writeStringField(out, 43, replyToken);

            return out.toByteArray();
        }

        public static Bulletin decode(byte[] data) {
            Reader reader = new Reader(data);
            String bId = null;
            String sId = null;
            String sDisplayName = null;
            String t = null;
            String sub = null;
            String msg = null;
            String pubId = null;
            String recId = null;
            String repToken = null;
            byte[] image = null;
            int attachmentType = 0;
            boolean sound = true;
            int alertType = 2;
            long ts = System.currentTimeMillis();
            int decodedFeed = 59;
            int decodedSubtype = 2;
            Boolean decodedTurnsOnDisplay = null;
            TextInputAction decodedReply = null;
            List<SupplementaryAction> decodedActions = new ArrayList<>();

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> bId = reader.readString();
                    case 2 -> sId = reader.readString();
                    case 3 -> sDisplayName = reader.readString();
                    case 4 -> t = reader.readString();
                    case 5 -> sub = reader.readString();
                    case 6 -> msg = reader.readString();
                    case 7 -> {
                        if ((tag & 7) == WIRE_FIXED64) {
                            double d = Double.longBitsToDouble(reader.readFixed64());
                            ts = (long) (d * 1000);
                        } else {
                            reader.skipField(tag);
                        }
                    }
                    case 8 -> image = reader.readBytes();
                    case 27 -> attachmentType = (int) reader.readVarint();
                    case 9 -> {
                        byte[] rawAction = reader.readBytes();
                        try {
                            Object parsed = decodeActionSubmessage(rawAction);
                            if (parsed instanceof TextInputAction reply) decodedReply = reply;
                            else if (parsed instanceof SupplementaryAction action) decodedActions.add(action);
                        } finally { Arrays.fill(rawAction, (byte) 0); }
                    }
                    case 10 -> decodedFeed = (int) reader.readVarint();
                    case 12 -> recId = reader.readString();
                    case 13 -> pubId = reader.readString();
                    case 15 -> decodedSubtype = (int) reader.readVarint();
                    case 19 -> sound = reader.readVarint() != 0;
                    case 24 -> alertType = (int) reader.readVarint();
                    case 30 -> decodedTurnsOnDisplay = reader.readVarint() != 0;
                    case 43 -> repToken = reader.readString();
                    default -> reader.skipField(tag);
                }
            }
            Bulletin bulletin = new Bulletin(bId, sId, sDisplayName, t, sub, msg, pubId, recId, repToken, sound, alertType, ts)
                    .withFeed(decodedFeed)
                    .withSectionSubtype(decodedSubtype);
            if (image != null) {
                try { if (attachmentType == 1) bulletin.withImage(image); }
                finally { Arrays.fill(image, (byte) 0); }
            }
            if (decodedTurnsOnDisplay != null) bulletin.withTurnsOnDisplay(decodedTurnsOnDisplay);
            if (decodedReply != null) bulletin.withTextInputAction(decodedReply);
            for (SupplementaryAction action : decodedActions) bulletin.addSupplementaryAction(action);
            return bulletin;
        }

        private static Object decodeActionSubmessage(byte[] data) {
            Reader r = new Reader(data);
            String id = null;
            String title = null;
            boolean destructive = false;
            int behavior = 0;
            String sendTitle = "Send";
            while (r.hasRemaining()) {
                int tag = r.readTag();
                switch (tag >>> 3) {
                    case 1 -> id = r.readString();
                    case 2 -> {
                        byte[] appBytes = r.readBytes();
                        try {
                            Reader ar = new Reader(appBytes);
                            while (ar.hasRemaining()) {
                                int atag = ar.readTag();
                                switch (atag >>> 3) {
                                    case 1 -> title = ar.readString();
                                    case 3 -> destructive = ar.readVarint() != 0;
                                    default -> ar.skipField(atag);
                                }
                            }
                        } finally { Arrays.fill(appBytes, (byte) 0); }
                    }
                    case 5 -> behavior = (int) r.readVarint();
                    case 6 -> {
                        byte[] params = r.readBytes();
                        try {
                            Object decoded = AppleBinaryPropertyList.decode(params);
                            if (decoded instanceof Map<?, ?> map
                                    && map.get("UNNotificationActionTextInputButtonTitle") instanceof String s
                                    && !s.isBlank()) {
                                sendTitle = s;
                            }
                        } catch (RuntimeException ignored) { }
                        finally { Arrays.fill(params, (byte) 0); }
                    }
                    default -> r.skipField(tag);
                }
            }
            if (id == null || id.isBlank() || title == null) return null;
            if (behavior == 1) return new TextInputAction(id, title, sendTitle);
            if (title.isBlank()) return null;
            return new SupplementaryAction(id, title, destructive);
        }
    }

    /** Apply today's setting to a locally generated bulletin queued before images were disabled. */
    static byte[] withoutImage(byte[] payload) {
        BulletinRequest request = BulletinRequest.decode(payload);
        if (request.bulletin == null || request.bulletin.image == null) return payload;
        Arrays.fill(request.bulletin.image, (byte) 0);
        request.bulletin.image = null;
        return request.encode();
    }

    /** Inline bytes are durable IPC storage; modern Watch rendering needs an IDS file first. */
    static ImageTransfer prepareImageTransfer(byte[] request, BulletinTransportSession session, boolean resumable) {
        Reader reader = new Reader(request);
        byte[] bulletinBytes = null;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            if (tag >>> 3 == 1) {
                if (bulletinBytes != null) throw new IllegalArgumentException("Duplicate bulletin");
                bulletinBytes = reader.readBytes();
            } else reader.skipField(tag);
        }
        if (bulletinBytes == null) return null;
        byte[] image = null, chunk = null, changed = null;
        try {
            Bulletin bulletin = Bulletin.decode(bulletinBytes);
            image = bulletin.image();
            if (image == null) return null;
            String path = "/tmp/" + UUID.nameUUIDFromBytes(bulletin.bulletinId.getBytes(StandardCharsets.UTF_8))
                    + (image[0] == (byte) 0x89 ? ".png" : ".jpg");
            // iOS17 attachmentKey:nil = sectionID--publisherMatchID. Type1 is attachment file.
            chunk = resumable ? image.clone() : ByteBuffer.allocate(8 + image.length).putLong(0).put(image).array();
            byte[] header = AppleBinaryPropertyList.encode(Map.of(
                    "ids-message-resource-transfer-total-bytes", image.length,
                    "ids-message-resource-transfer-url", path,
                    "ids-message-resource-transfer-data", chunk,
                    "ids-message-resource-transfer-expiry-date", (System.currentTimeMillis() + 60_000) / 1000.0 - 978307200.0,
                    "ids-message-resource-transfer-metadata", session.fileMetadata(Map.of("BLTFileURLType", 1,
                            "BLTFileURLKey", bulletin.sectionId + "--" + bulletin.publisherBulletinId))));
            byte[] resource = header;
            if (resumable) {
                // Watch10's observed JW first frame: marker1 + gzip(header), raw initial data.
                var compressed = new ByteArrayOutputStream(); compressed.write(1);
                try (var gzip = new java.util.zip.GZIPOutputStream(compressed)) { gzip.write(header); }
                catch (java.io.IOException failed) { throw new IllegalStateException(failed); }
                finally { Arrays.fill(header, (byte) 0); }
                resource = compressed.toByteArray();
            }
            changed = replaceBytesField(bulletinBytes, 8, 33, ("file://" + path).getBytes(StandardCharsets.UTF_8));
            return new ImageTransfer(replaceBytesField(request, 1, 1, changed), resource);
        } finally {
            Arrays.fill(bulletinBytes, (byte) 0);
            if (image != null) Arrays.fill(image, (byte) 0);
            if (chunk != null) Arrays.fill(chunk, (byte) 0);
            if (changed != null) Arrays.fill(changed, (byte) 0);
        }
    }

    // Preserve actions, icons, unknown fields and request flags byte-for-byte.
    private static byte[] replaceBytesField(byte[] source, int removed, int added, byte[] value) {
        Reader reader = new Reader(source);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (reader.hasRemaining()) {
            int start = reader.offset, tag = reader.readTag();
            reader.skipField(tag);
            if (tag >>> 3 != removed && tag >>> 3 != added) out.write(source, start, reader.offset - start);
        }
        writeBytesField(out, added, value);
        return out.toByteArray();
    }

    record ImageTransfer(byte[] request, byte[] resource) implements AutoCloseable {
        @Override public void close() { Arrays.fill(request, (byte) 0); Arrays.fill(resource, (byte) 0); }
    }

    public static final class BulletinRequest {
        public final Bulletin bulletin;
        public final boolean shouldPlayLightsAndSirens;
        public final long timestampMs;
        public final int updateType;

        public BulletinRequest(
                Bulletin bulletin,
                boolean shouldPlayLightsAndSirens,
                long timestampMs,
                int updateType) {
            this.bulletin = bulletin;
            this.shouldPlayLightsAndSirens = shouldPlayLightsAndSirens;
            this.timestampMs = timestampMs > 0 ? timestampMs : System.currentTimeMillis();
            this.updateType = updateType;
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (bulletin != null) {
                writeBytesField(out, 1, bulletin.encode());
            }
            writeTag(out, 2, WIRE_VARINT);
            writeVarint(out, shouldPlayLightsAndSirens ? 1 : 0);

            writeTag(out, 3, WIRE_FIXED64);
            writeFixed64(out, Double.doubleToRawLongBits(timestampMs / 1000.0));

            writeTag(out, 4, WIRE_VARINT);
            writeVarint(out, updateType);

            return out.toByteArray();
        }

        public static BulletinRequest decode(byte[] data) {
            Reader reader = new Reader(data);
            Bulletin b = null;
            boolean sirens = true;
            long ts = System.currentTimeMillis();
            int uType = 0;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> b = Bulletin.decode(reader.readBytes());
                    case 2 -> sirens = reader.readVarint() != 0;
                    case 3 -> {
                        if ((tag & 7) == WIRE_FIXED64) {
                            double d = Double.longBitsToDouble(reader.readFixed64());
                            ts = (long) (d * 1000);
                        } else {
                            reader.skipField(tag);
                        }
                    }
                    case 4 -> uType = (int) reader.readVarint();
                    default -> reader.skipField(tag);
                }
            }
            return new BulletinRequest(b, sirens, ts, uType);
        }
    }

    public static final class RemoveBulletinRequest {
        public final String publisherBulletinId;
        public final String recordId;
        public final String sectionId;

        public RemoveBulletinRequest(
                String publisherBulletinId,
                String recordId,
                String sectionId) {
            this.publisherBulletinId = publisherBulletinId;
            this.recordId = recordId;
            this.sectionId = sectionId;
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (publisherBulletinId != null) writeStringField(out, 1, publisherBulletinId);
            if (recordId != null) writeStringField(out, 2, recordId);
            if (sectionId != null) writeStringField(out, 3, sectionId);
            return out.toByteArray();
        }

        public static RemoveBulletinRequest decode(byte[] data) {
            Reader reader = new Reader(data);
            String pubId = null;
            String recId = null;
            String sId = null;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> pubId = reader.readString();
                    case 2 -> recId = reader.readString();
                    case 3 -> sId = reader.readString();
                    default -> reader.skipField(tag);
                }
            }
            return new RemoveBulletinRequest(pubId, recId, sId);
        }

        static RemoveBulletinRequest decodeExact(byte[] data) {
            RemoveBulletinRequest value = decode(data);
            if (value.publisherBulletinId == null || value.publisherBulletinId.isBlank() || value.publisherBulletinId.length() > 128
                    || value.recordId == null || value.recordId.isBlank() || value.recordId.length() > 128
                    || value.sectionId == null || value.sectionId.isBlank() || value.sectionId.length() > 512) {
                throw new IllegalArgumentException("Removal requires exact bounded identity");
            }
            return value;
        }
    }

    public static final class DismissActionRequest {
        public final String publisherBulletinId;
        public final String recordId;
        public final String sectionId;

        public DismissActionRequest(
                String publisherBulletinId,
                String recordId,
                String sectionId) {
            this.publisherBulletinId = publisherBulletinId;
            this.recordId = recordId;
            this.sectionId = sectionId;
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (publisherBulletinId != null) writeStringField(out, 1, publisherBulletinId);
            if (recordId != null) writeStringField(out, 2, recordId);
            if (sectionId != null) writeStringField(out, 3, sectionId);
            return out.toByteArray();
        }

        public static DismissActionRequest decode(byte[] data) {
            Reader reader = new Reader(data);
            String pubId = null;
            String recId = null;
            String sId = null;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> pubId = reader.readString();
                    case 2 -> recId = reader.readString();
                    case 3 -> sId = reader.readString();
                    default -> reader.skipField(tag);
                }
            }
            return new DismissActionRequest(pubId, recId, sId);
        }
    }

    public static final class SupplementaryActionRequest {
        public final String identifier;
        public final String publisherBulletinId;
        public final String recordId;
        public final String sectionId;
        public final String replyText;
        public final boolean hasActionInfo;

        public SupplementaryActionRequest(
                String identifier,
                String publisherBulletinId,
                String recordId,
                String sectionId,
                String replyText) {
            this(identifier, publisherBulletinId, recordId, sectionId, replyText, replyText != null);
        }

        public SupplementaryActionRequest(
                String identifier,
                String publisherBulletinId,
                String recordId,
                String sectionId,
                String replyText,
                boolean hasActionInfo) {
            this.identifier = identifier;
            this.publisherBulletinId = publisherBulletinId;
            this.recordId = recordId;
            this.sectionId = sectionId;
            this.replyText = replyText;
            this.hasActionInfo = hasActionInfo;
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (identifier != null) writeStringField(out, 1, identifier);
            if (publisherBulletinId != null) writeStringField(out, 2, publisherBulletinId);
            if (recordId != null) writeStringField(out, 3, recordId);
            if (sectionId != null) writeStringField(out, 4, sectionId);
            if (replyText != null) {
                ByteArrayOutputStream actionInfo = new ByteArrayOutputStream();
                byte[] context = AppleBinaryPropertyList.encode(Map.of("userResponseInfo",
                        Map.of("UIUserNotificationActionResponseTypedTextKey", replyText)));
                writeBytesField(actionInfo, 4, context);
                writeBytesField(out, 5, actionInfo.toByteArray());
                Arrays.fill(context, (byte) 0);
            }
            return out.toByteArray();
        }

        public static SupplementaryActionRequest decode(byte[] data) {
            Reader reader = new Reader(data);
            String id = null;
            String pubId = null;
            String recId = null;
            String sId = null;
            String text = null;
            boolean actionInfoSeen = false;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> id = reader.readString();
                    case 2 -> pubId = reader.readString();
                    case 3 -> recId = reader.readString();
                    case 4 -> sId = reader.readString();
                    case 5 -> {
                        actionInfoSeen = true;
                        byte[] raw = reader.readBytes();
                        try { text = extractReplyText(raw); }
                        finally { Arrays.fill(raw, (byte) 0); }
                    }
                    default -> reader.skipField(tag);
                }
            }
            return new SupplementaryActionRequest(id, pubId, recId, sId, text, actionInfoSeen);
        }

        private static String extractReplyText(byte[] raw) {
            Reader r = new Reader(raw);
            String text = null;
            boolean contextSeen = false;
            while (r.hasRemaining()) {
                int tag = r.readTag();
                if ((tag >>> 3) == 4) {
                    if (contextSeen) throw new IllegalArgumentException("Duplicate action context");
                    contextSeen = true;
                    byte[] context = r.readBytes();
                    try {
                        Object decoded = AppleBinaryPropertyList.decode(context);
                        if (decoded instanceof Map<?, ?> root
                                && root.get("userResponseInfo") instanceof Map<?, ?> response
                                && response.get("UIUserNotificationActionResponseTypedTextKey") instanceof String reply) {
                            if (reply.length() > 4096) throw new IllegalArgumentException("Reply too long");
                            text = reply;
                        }
                    } finally { Arrays.fill(context, (byte) 0); }
                } else {
                    r.skipField(tag);
                }
            }
            return text;
        }
    }

    public static final class DidPlayLightsAndSirens {
        public final Boolean didPlay;
        public final String publisherMatchId;
        public final String sectionId;
        public final Double dateSeconds;
        public final String replyToken;

        public DidPlayLightsAndSirens(
                Boolean didPlay, String publisherMatchId, String sectionId,
                Double dateSeconds, String replyToken) {
            this.didPlay = didPlay;
            this.publisherMatchId = publisherMatchId;
            this.sectionId = sectionId;
            this.dateSeconds = dateSeconds;
            this.replyToken = replyToken;
        }

        public static DidPlayLightsAndSirens decode(byte[] data) {
            Reader reader = new Reader(data);
            Boolean played = null;
            String pubId = null;
            String sId = null;
            Double date = null;
            String token = null;
            int seen = 0;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                if (field >= 1 && field <= 5) {
                    if ((seen & (1 << field)) != 0) throw new IllegalArgumentException("Duplicate confirmation field");
                    seen |= 1 << field;
                }
                switch (field) {
                    case 1 -> {
                        long value = reader.readVarint();
                        if (value != 0 && value != 1) throw new IllegalArgumentException("Invalid played flag");
                        played = value == 1;
                    }
                    case 2 -> pubId = reader.readString();
                    case 3 -> sId = reader.readString();
                    case 4 -> {
                        date = Double.longBitsToDouble(reader.readFixed64());
                        if (!Double.isFinite(date)) throw new IllegalArgumentException("Invalid confirmation date");
                    }
                    case 5 -> token = reader.readString();
                    default -> reader.skipField(tag);
                }
            }
            return new DidPlayLightsAndSirens(played, pubId, sId, date, token);
        }
    }

    public static final class Trailer {
        public final int sequence;
        public final boolean flag;
        public final UUID sessionId;
        public final Integer state;

        public Trailer(int sequence, boolean flag, UUID sessionId, Integer state) {
            this.sequence = sequence;
            this.flag = flag;
            this.sessionId = sessionId != null ? sessionId : UUID.randomUUID();
            this.state = state;
        }

        public byte[] encodeWithLengthSuffix() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeTag(out, 1, WIRE_VARINT);
            writeVarint(out, sequence);

            if (flag) {
                writeTag(out, 2, WIRE_VARINT);
                writeVarint(out, 1);
            }

            ByteBuffer bb = ByteBuffer.wrap(new byte[16]);
            bb.putLong(sessionId.getMostSignificantBits());
            bb.putLong(sessionId.getLeastSignificantBits());
            writeBytesField(out, 3, bb.array());

            if (state != null) {
                writeTag(out, 4, WIRE_VARINT);
                writeVarint(out, state);
            }

            byte[] trailerBytes = out.toByteArray();
            int len = trailerBytes.length;
            ByteBuffer result = ByteBuffer.allocate(len + 2);
            result.put(trailerBytes);
            result.order(ByteOrder.LITTLE_ENDIAN);
            result.putShort((short) len);
            return result.array();
        }

        public static Trailer decode(byte[] data) {
            Reader reader = new Reader(data);
            int seq = -1;
            boolean fl = false;
            UUID sess = null;
            Integer st = null;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> {
                        long value = reader.readVarint();
                        if (value < 0 || value > Integer.MAX_VALUE || seq >= 0) throw new IllegalArgumentException("Invalid trailer sequence");
                        seq = (int) value;
                    }
                    case 2 -> fl = reader.readVarint() != 0;
                    case 3 -> {
                        byte[] uuidBytes = reader.readBytes();
                        if (uuidBytes.length == 16 && sess == null) {
                            ByteBuffer bb = ByteBuffer.wrap(uuidBytes);
                            sess = new UUID(bb.getLong(), bb.getLong());
                        } else throw new IllegalArgumentException("Invalid trailer UUID");
                    }
                    case 4 -> st = (int) reader.readVarint();
                    default -> reader.skipField(tag);
                }
            }
            if (seq < 0 || sess == null) throw new IllegalArgumentException("Missing trailer identity");
            return new Trailer(seq, fl, sess, st);
        }
    }

    public static final class MessageAndTrailer {
        public final byte[] messagePayload;
        public final Trailer trailer;

        public MessageAndTrailer(byte[] messagePayload, Trailer trailer) {
            this.messagePayload = messagePayload;
            this.trailer = trailer;
        }
    }

    /**
     * Splits a raw bulletin payload into the core protobuf payload and the trailer.
     */
    public static MessageAndTrailer splitTrailer(byte[] rawPayload) {
        if (rawPayload == null || rawPayload.length < 4) {
            return new MessageAndTrailer(rawPayload != null ? rawPayload : new byte[0], null);
        }
        int total = rawPayload.length;
        ByteBuffer bb = ByteBuffer.wrap(rawPayload, total - 2, 2);
        bb.order(ByteOrder.LITTLE_ENDIAN);
        int trailerLen = bb.getShort() & 0xffff;

        if (trailerLen <= 0 || trailerLen > total - 2) {
            // No valid trailer suffix found
            return new MessageAndTrailer(rawPayload, null);
        }

        int trailerStart = total - 2 - trailerLen;
        byte[] messageBytes = Arrays.copyOfRange(rawPayload, 0, trailerStart);
        byte[] trailerBytes = Arrays.copyOfRange(rawPayload, trailerStart, total - 2);

        try {
            Trailer trailer = Trailer.decode(trailerBytes);
            return new MessageAndTrailer(messageBytes, trailer);
        } catch (Exception ignored) {
            Arrays.fill(messageBytes, (byte) 0);
            return new MessageAndTrailer(rawPayload, null);
        } finally {
            Arrays.fill(trailerBytes, (byte) 0);
        }
    }

    /** BLTPBSectionIconVariant (com.apple.private.alloy.bulletindistributor.settings). */
    public record SectionIconVariant(int format, byte[] imageData, boolean precomposed) {
        static final int MAX_IMAGE_BYTES = 16 * 1024;
        public byte[] encode() {
            if (imageData == null || imageData.length < 1 || imageData.length > MAX_IMAGE_BYTES || format < 0) {
                throw new IllegalArgumentException("Invalid section icon variant");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeTag(out, 1, WIRE_VARINT);
            writeVarint(out, format);
            writeBytesField(out, 2, imageData);
            writeTag(out, 3, WIRE_VARINT);
            writeVarint(out, precomposed ? 1 : 0);
            return out.toByteArray();
        }
        public static SectionIconVariant decode(byte[] data) {
            Reader reader = new Reader(data);
            int format = -1;
            byte[] imageData = null;
            boolean precomposed = true;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> {
                        long v = reader.readVarint();
                        if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid icon format");
                        format = (int) v;
                    }
                    case 2 -> imageData = reader.readBytes();
                    case 3 -> precomposed = reader.readVarint() != 0;
                    default -> reader.skipField(tag);
                }
            }
            if (format < 0 || imageData == null || imageData.length < 1 || imageData.length > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException("Invalid section icon variant");
            }
            return new SectionIconVariant(format, imageData, precomposed);
        }
    }

    /** BLTPBSectionIcon wrapping one or more BLTPBSectionIconVariant entries. */
    public record SectionIcon(List<SectionIconVariant> variants) {
        public byte[] encode() {
            if (variants == null || variants.isEmpty() || variants.size() > 4) {
                throw new IllegalArgumentException("Invalid section icon variants");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (SectionIconVariant variant : variants) {
                if (variant == null) throw new IllegalArgumentException("Null section icon variant");
                writeBytesField(out, 1, variant.encode());
            }
            return out.toByteArray();
        }
        public static SectionIcon decode(byte[] data) {
            Reader reader = new Reader(data);
            List<SectionIconVariant> variants = new ArrayList<>();
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                if ((tag >>> 3) == 1) {
                    if (variants.size() >= 4) throw new IllegalArgumentException("Too many section icon variants");
                    variants.add(SectionIconVariant.decode(reader.readBytes()));
                } else {
                    reader.skipField(tag);
                }
            }
            if (variants.isEmpty()) throw new IllegalArgumentException("Missing section icon variants");
            return new SectionIcon(List.copyOf(variants));
        }
    }

    /** BLTPBSectionInfo synced over com.apple.private.alloy.bulletindistributor.settings. */
    public record SectionInfo(String sectionId, String displayName, boolean allowsNotifications, SectionIcon icon) {
        public byte[] encode() {
            if (sectionId == null || sectionId.isBlank() || sectionId.length() > 256
                    || displayName == null || displayName.isBlank() || displayName.length() > 256) {
                throw new IllegalArgumentException("Invalid section info");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeStringField(out, 1, sectionId);
            writeTag(out, 3, WIRE_VARINT); writeVarint(out, 0); // sectionType: app
            writeTag(out, 4, WIRE_VARINT); writeVarint(out, 0); // sectionCategory: default
            writeTag(out, 5, WIRE_VARINT); writeVarint(out, 0); // suppressFromSettings
            writeTag(out, 6, WIRE_VARINT); writeVarint(out, 1); // showsInNotificationCenter
            writeTag(out, 7, WIRE_VARINT); writeVarint(out, 1); // showsInLockScreen
            writeTag(out, 8, WIRE_VARINT); writeVarint(out, allowsNotifications ? 1 : 0); // showsOnExternalDevices
            writeTag(out, 9, WIRE_VARINT); writeVarint(out, 5); // notificationCenterLimit
            writeTag(out, 10, WIRE_VARINT); writeVarint(out, 7); // pushSettings (badge|sound|alert)
            writeTag(out, 11, WIRE_VARINT); writeVarint(out, 1); // alertType: banner
            writeTag(out, 12, WIRE_VARINT); writeVarint(out, 1); // showsMessagePreview
            writeTag(out, 13, WIRE_VARINT); writeVarint(out, allowsNotifications ? 1 : 0); // allowsNotifications
            writeStringField(out, 15, displayName);
            writeTag(out, 19, WIRE_VARINT); writeVarint(out, 2); // version
            if (icon != null) writeBytesField(out, 22, icon.encode());
            writeTag(out, 24, WIRE_VARINT); writeVarint(out, allowsNotifications ? 1 : 0); // phoneAllowsNotifications
            writeTag(out, 26, WIRE_VARINT); writeVarint(out, 0); // groupingSetting: automatic
            int auth = allowsNotifications ? 2 : 1; // BBAuthorizationStatusAuthorized=2, Denied=1
            writeTag(out, 28, WIRE_VARINT); writeVarint(out, auth);
            writeTag(out, 29, WIRE_VARINT); writeVarint(out, auth);
            writeTag(out, 30, WIRE_VARINT); writeVarint(out, 2); // lockScreenSetting
            writeTag(out, 31, WIRE_VARINT); writeVarint(out, 2); // notificationCenterSetting
            return out.toByteArray();
        }
        public static SectionInfo decode(byte[] data) {
            Reader reader = new Reader(data);
            String sId = null;
            String dName = null;
            Boolean allows = null;
            SectionIcon icon = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> sId = reader.readString();
                    case 13 -> allows = reader.readVarint() != 0;
                    case 15 -> dName = reader.readString();
                    case 22 -> icon = SectionIcon.decode(reader.readBytes());
                    default -> reader.skipField(tag);
                }
            }
            return new SectionInfo(sId, dName, allows == null || allows, icon);
        }
    }

    /** BLTPBSetSectionInfoRequest (protobuf type 13 on bulletindistributor.settings). */
    public record SetSectionInfoRequest(SectionInfo sectionInfo) {
        static final int MAX_BYTES = 24 * 1024;
        public byte[] encode() {
            if (sectionInfo == null) throw new IllegalArgumentException("Missing sectionInfo");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeBytesField(out, 1, sectionInfo.encode());
            byte[] encoded = out.toByteArray();
            if (encoded.length > MAX_BYTES) throw new IllegalArgumentException("SectionInfo exceeds limit");
            return encoded;
        }
        public static SetSectionInfoRequest decodeExact(byte[] data) {
            if (data == null || data.length < 1 || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid SetSectionInfoRequest size");
            }
            Reader reader = new Reader(data);
            SectionInfo info = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                if ((tag >>> 3) == 1) info = SectionInfo.decode(reader.readBytes());
                else reader.skipField(tag);
            }
            if (info == null || info.sectionId() == null || info.sectionId().isBlank() || info.sectionId().length() > 256
                    || info.displayName() == null || info.displayName().isBlank() || info.displayName().length() > 256) {
                throw new IllegalArgumentException("Missing section identity");
            }
            return new SetSectionInfoRequest(info);
        }
    }

    /**
     * Packs a message payload and appends a valid session trailer.
     */
    public static byte[] packWithTrailer(byte[] messagePayload, UUID sessionId, int sequence, boolean flag, Integer state) {
        Trailer trailer = new Trailer(sequence, flag, sessionId, state);
        byte[] trailerWithSuffix = trailer.encodeWithLengthSuffix();
        ByteArrayOutputStream out = new ByteArrayOutputStream(messagePayload.length + trailerWithSuffix.length);
        out.writeBytes(messagePayload);
        out.writeBytes(trailerWithSuffix);
        return out.toByteArray();
    }

    // --- Protobuf wire encoding/decoding helpers ---

    private static void writeTag(ByteArrayOutputStream output, int field, int wireType) {
        writeVarint(output, ((long) field << 3) | wireType);
    }

    private static void writeVarint(ByteArrayOutputStream output, long value) {
        do {
            int next = (int) value & 0x7f;
            value >>>= 7;
            if (value != 0) next |= 0x80;
            output.write(next);
        } while (value != 0);
    }

    private static void writeFixed64(ByteArrayOutputStream output, long value) {
        for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) {
            output.write((int) (value >>> shift) & 0xff);
        }
    }

    private static void writeStringField(ByteArrayOutputStream output, int field, String value) {
        if (value == null) return;
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        writeBytesField(output, field, encoded);
    }

    private static void writeBytesField(ByteArrayOutputStream output, int field, byte[] value) {
        if (value == null) return;
        writeTag(output, field, WIRE_LENGTH_DELIMITED);
        writeVarint(output, value.length);
        output.writeBytes(value);
    }

    private static final class Reader {
        private final byte[] data;
        private int offset;
        private int wire = -1;

        Reader(byte[] data) {
            if (data == null || data.length > MAX_PAYLOAD_LENGTH) throw new IllegalArgumentException("Invalid protobuf size");
            this.data = data;
            this.offset = 0;
        }

        boolean hasRemaining() {
            return offset < data.length;
        }

        int readTag() {
            long value = rawVarint();
            if (value <= 0 || value > 0xffff_ffffL || (value >>> 3) == 0) throw new IllegalArgumentException("Invalid protobuf tag");
            wire = (int) value & 7;
            if (wire != 0 && wire != 1 && wire != 2 && wire != 5) throw new IllegalArgumentException("Unsupported protobuf wire type");
            return (int) value;
        }

        long readVarint() {
            expect(WIRE_VARINT);
            return rawVarint();
        }

        private long rawVarint() {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                require(1);
                int next = data[offset++] & 0xff;
                if (shift == 63 && (next & 0xfe) != 0) throw new IllegalArgumentException("Varint overflow");
                value |= (long) (next & 0x7f) << shift;
                if ((next & 0x80) == 0) return value;
            }
            throw new IllegalArgumentException("Truncated varint");
        }

        long readFixed64() {
            expect(WIRE_FIXED64);
            require(8);
            long value = 0;
            for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) {
                value |= (long) (data[offset++] & 0xff) << shift;
            }
            return value;
        }

        byte[] readBytes() {
            expect(WIRE_LENGTH_DELIMITED);
            long len = rawVarint();
            if (len < 0 || len > data.length - offset) throw new IllegalArgumentException("Truncated protobuf bytes");
            byte[] val = Arrays.copyOfRange(data, offset, offset + (int) len);
            offset += (int) len;
            return val;
        }

        String readString() {
            byte[] b = readBytes();
            try {
                if (b.length > MAX_STRING_LENGTH) throw new IllegalArgumentException("String too long");
                return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
            } catch (CharacterCodingException invalid) {
                throw new IllegalArgumentException("Invalid UTF-8", invalid);
            } finally { Arrays.fill(b, (byte) 0); }
        }

        private void expect(int expected) {
            if (wire != expected) throw new IllegalArgumentException("Wrong protobuf wire type");
        }
        private void require(int length) {
            if (length < 0 || length > data.length - offset) throw new IllegalArgumentException("Truncated protobuf field");
        }

        void skipField(int tag) {
            switch (tag & 7) {
                case WIRE_VARINT -> rawVarint();
                case WIRE_FIXED64 -> { require(8); offset += 8; }
                case WIRE_LENGTH_DELIMITED -> {
                    long len = rawVarint();
                    if (len < 0 || len > data.length - offset) throw new IllegalArgumentException("Truncated unknown field");
                    offset += (int) len;
                }
                case WIRE_FIXED32 -> { require(4); offset += 4; }
                default -> throw new IllegalArgumentException("Unsupported protobuf wire type");
            }
        }
    }
}
