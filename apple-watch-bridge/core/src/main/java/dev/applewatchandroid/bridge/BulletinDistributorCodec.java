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
    public static final int TYPE_DID_PLAY_LIGHTS_AND_SIRENS = 9;
    public static final int TYPE_REMOVE_BULLETIN_FROM_WATCH = 10;
    public static final int TYPE_ACK_INITIAL_SEQUENCE = 12;
    public static final int TYPE_SET_SECTION_INFO = 13;
    public static final int TYPE_SET_SECTION_SUBTYPE_ICON = 14;
    public static final int TYPE_REMOVE_SECTION = 19;
    public static final int TYPE_SET_NOTIFICATIONS_ALERT_LEVEL = 20;
    public static final int TYPE_SET_NOTIFICATIONS_GROUPING = 21;
    public static final int TYPE_SET_NOTIFICATIONS_SOUND = 22;
    public static final int TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT = 23;

    public static final int UPDATE_TYPE_ADD = 0;
    public static final int UPDATE_TYPE_MODIFY = 1;

    /** Bulletin image budget shared with the extractor and Watch attachment transfer. */
    public static final int MAX_IMAGE_BYTES = 65_536;
    /** Bound for the resource-transfer bplist carrying an image plus transport metadata. */
    public static final int MAX_IMAGE_RESOURCE_BYTES = 72_000;

    public static final int INTERRUPTION_LEVEL_PASSIVE = 0;
    public static final int INTERRUPTION_LEVEL_ACTIVE = 1;
    public static final int INTERRUPTION_LEVEL_TIME_SENSITIVE = 2;
    public static final int INTERRUPTION_LEVEL_CRITICAL = 3;

    public static final int ALERT_LEVEL_OFF = 0;
    public static final int ALERT_LEVEL_NOTIFICATION_CENTER = 1;
    public static final int ALERT_LEVEL_ALL = 2;
    public static final int ALERT_LEVEL_NON_CRITICAL = 3;

    public static final int GROUPING_DEFAULT = 0;
    public static final int GROUPING_BY_APP = 1;
    public static final int GROUPING_OFF = 2;

    public static final int SOUND_OFF = 0;
    public static final int SOUND_ON = 1;

    public static final int CRITICAL_ALERT_NOT_SUPPORTED = 0;
    public static final int CRITICAL_ALERT_OFF = 1;
    public static final int CRITICAL_ALERT_ON = 2;

    public static final String SETTINGS_COMMAND_PREFIX = "SEND_BULLETIN_SETTINGS:";
    public static final String TEST_BULLETIN_COMMAND_PREFIX = "SEND_TEST_BULLETIN:";
    private static final int MAX_SETTINGS_COMMAND_BASE64_CHARS = 8_192;
    private static final int MAX_TEST_BULLETIN_COMMAND_CHARS = 8_192;
    private static final java.util.regex.Pattern STRICT_BASE64 =
            java.util.regex.Pattern.compile("[A-Za-z0-9+/]+={0,2}");
    private static final java.util.regex.Pattern SAFE_TEST_SECTION_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,256}");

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

    /** BLTPBContact nested inside BLTPBCommunicationContext (tags 5 and 6). */
    public record Contact(
            String handle,
            int handleType,
            String serviceName,
            String displayName,
            String cnContactIdentifier,
            String cnContactFullname,
            boolean cnContactIdentifierSuggested,
            Boolean displayNameSuggested,
            String customIdentifier) {
        private static final int MAX_FIELD_CHARS = 1024;

        public Contact {
            if (handleType < 0) throw new IllegalArgumentException("Invalid contact handleType");
            requireOptionalLength(handle, MAX_FIELD_CHARS);
            requireOptionalLength(serviceName, MAX_FIELD_CHARS);
            requireOptionalLength(displayName, MAX_FIELD_CHARS);
            requireOptionalLength(cnContactIdentifier, MAX_FIELD_CHARS);
            requireOptionalLength(cnContactFullname, MAX_FIELD_CHARS);
            requireOptionalLength(customIdentifier, MAX_FIELD_CHARS);
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (handle != null) writeStringField(out, 1, handle);
            writeTag(out, 2, WIRE_VARINT); writeVarint(out, handleType);
            if (serviceName != null) writeStringField(out, 3, serviceName);
            if (displayName != null) writeStringField(out, 4, displayName);
            if (cnContactIdentifier != null) writeStringField(out, 5, cnContactIdentifier);
            if (cnContactFullname != null) writeStringField(out, 6, cnContactFullname);
            writeTag(out, 7, WIRE_VARINT); writeVarint(out, cnContactIdentifierSuggested ? 1 : 0);
            if (displayNameSuggested != null) {
                writeTag(out, 8, WIRE_VARINT); writeVarint(out, displayNameSuggested ? 1 : 0);
            }
            if (customIdentifier != null) writeStringField(out, 9, customIdentifier);
            return out.toByteArray();
        }

        public static Contact decode(byte[] data) {
            Reader reader = new Reader(data);
            String handle = null;
            int handleType = 0;
            String serviceName = null;
            String displayName = null;
            String cnContactIdentifier = null;
            String cnContactFullname = null;
            boolean cnContactIdentifierSuggested = false;
            Boolean displayNameSuggested = null;
            String customIdentifier = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> handle = reader.readString();
                    case 2 -> {
                        long v = reader.readVarint();
                        if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid contact handleType");
                        handleType = (int) v;
                    }
                    case 3 -> serviceName = reader.readString();
                    case 4 -> displayName = reader.readString();
                    case 5 -> cnContactIdentifier = reader.readString();
                    case 6 -> cnContactFullname = reader.readString();
                    case 7 -> cnContactIdentifierSuggested = readBoolean(reader);
                    case 8 -> displayNameSuggested = readBoolean(reader);
                    case 9 -> customIdentifier = reader.readString();
                    default -> reader.skipField(tag);
                }
            }
            return new Contact(handle, handleType, serviceName, displayName,
                    cnContactIdentifier, cnContactFullname, cnContactIdentifierSuggested,
                    displayNameSuggested, customIdentifier);
        }
    }

    /** BLTPBCommunicationContext nested inside BLTPBBulletin (tag 58). */
    public record CommunicationContext(
            String identifier,
            String bundleIdentifier,
            byte[] associatedObjectUriData,
            String displayName,
            Contact sender,
            List<Contact> recipients,
            byte[] contentUrlData,
            Boolean mentionsCurrentUser,
            Boolean notifyRecipientAnyway,
            Boolean replyToCurrentUser,
            Integer recipientCount,
            String imageName,
            Boolean systemImage,
            Integer capability,
            List<Integer> capabilities) {
        private static final int MAX_FIELD_CHARS = 1024;
        private static final int MAX_URI_DATA_BYTES = 4096;
        private static final int MAX_RECIPIENTS = 64;
        private static final int MAX_CAPABILITIES = 32;

        public CommunicationContext {
            if (bundleIdentifier == null || bundleIdentifier.isBlank() || bundleIdentifier.length() > 256) {
                throw new IllegalArgumentException("Invalid communicationContext bundleIdentifier");
            }
            requireOptionalLength(identifier, MAX_FIELD_CHARS);
            requireOptionalLength(displayName, MAX_FIELD_CHARS);
            requireOptionalLength(imageName, MAX_FIELD_CHARS);
            if (associatedObjectUriData != null) {
                if (associatedObjectUriData.length > MAX_URI_DATA_BYTES) {
                    throw new IllegalArgumentException("associatedObjectUriData exceeds limit");
                }
                associatedObjectUriData = associatedObjectUriData.clone();
            }
            if (contentUrlData != null) {
                if (contentUrlData.length > MAX_URI_DATA_BYTES) {
                    throw new IllegalArgumentException("contentUrlData exceeds limit");
                }
                contentUrlData = contentUrlData.clone();
            }
            recipients = recipients == null ? List.of() : List.copyOf(recipients);
            if (recipients.size() > MAX_RECIPIENTS) {
                throw new IllegalArgumentException("Too many communicationContext recipients");
            }
            if (recipientCount != null && recipientCount < 0) {
                throw new IllegalArgumentException("Invalid recipientCount");
            }
            if (capability != null && capability < 0) {
                throw new IllegalArgumentException("Invalid capability");
            }
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
            if (capabilities.size() > MAX_CAPABILITIES) {
                throw new IllegalArgumentException("Too many communicationContext capabilities");
            }
            for (Integer cap : capabilities) {
                if (cap == null || cap < 0) throw new IllegalArgumentException("Invalid capability entry");
            }
        }

        @Override
        public byte[] associatedObjectUriData() {
            return associatedObjectUriData == null ? null : associatedObjectUriData.clone();
        }

        @Override
        public byte[] contentUrlData() {
            return contentUrlData == null ? null : contentUrlData.clone();
        }

        public byte[] encode() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (identifier != null) writeStringField(out, 1, identifier);
            writeStringField(out, 2, bundleIdentifier);
            if (associatedObjectUriData != null) writeBytesField(out, 3, associatedObjectUriData);
            if (displayName != null) writeStringField(out, 4, displayName);
            if (sender != null) writeBytesField(out, 5, sender.encode());
            for (Contact recipient : recipients) {
                writeBytesField(out, 6, recipient.encode());
            }
            if (contentUrlData != null) writeBytesField(out, 7, contentUrlData);
            if (mentionsCurrentUser != null) {
                writeTag(out, 8, WIRE_VARINT); writeVarint(out, mentionsCurrentUser ? 1 : 0);
            }
            if (notifyRecipientAnyway != null) {
                writeTag(out, 9, WIRE_VARINT); writeVarint(out, notifyRecipientAnyway ? 1 : 0);
            }
            if (replyToCurrentUser != null) {
                writeTag(out, 10, WIRE_VARINT); writeVarint(out, replyToCurrentUser ? 1 : 0);
            }
            if (recipientCount != null) {
                writeTag(out, 11, WIRE_VARINT); writeVarint(out, recipientCount);
            }
            if (imageName != null) writeStringField(out, 12, imageName);
            if (systemImage != null) {
                writeTag(out, 13, WIRE_VARINT); writeVarint(out, systemImage ? 1 : 0);
            }
            if (capability != null) {
                writeTag(out, 14, WIRE_VARINT); writeVarint(out, capability);
            }
            for (Integer cap : capabilities) {
                writeTag(out, 15, WIRE_VARINT); writeVarint(out, cap);
            }
            return out.toByteArray();
        }

        public static CommunicationContext decode(byte[] data) {
            Reader reader = new Reader(data);
            String identifier = null;
            String bundleIdentifier = null;
            byte[] associatedObjectUriData = null;
            String displayName = null;
            Contact sender = null;
            List<Contact> recipients = new ArrayList<>();
            byte[] contentUrlData = null;
            Boolean mentionsCurrentUser = null;
            Boolean notifyRecipientAnyway = null;
            Boolean replyToCurrentUser = null;
            Integer recipientCount = null;
            String imageName = null;
            Boolean systemImage = null;
            Integer capability = null;
            List<Integer> capabilities = new ArrayList<>();
            try {
                while (reader.hasRemaining()) {
                    int tag = reader.readTag();
                    switch (tag >>> 3) {
                        case 1 -> identifier = reader.readString();
                        case 2 -> bundleIdentifier = reader.readString();
                        case 3 -> {
                            if (associatedObjectUriData != null) Arrays.fill(associatedObjectUriData, (byte) 0);
                            associatedObjectUriData = reader.readBytes();
                        }
                        case 4 -> displayName = reader.readString();
                        case 5 -> {
                            byte[] raw = reader.readBytes();
                            try { sender = Contact.decode(raw); }
                            finally { Arrays.fill(raw, (byte) 0); }
                        }
                        case 6 -> {
                            if (recipients.size() >= MAX_RECIPIENTS) {
                                throw new IllegalArgumentException("Too many communicationContext recipients");
                            }
                            byte[] raw = reader.readBytes();
                            try { recipients.add(Contact.decode(raw)); }
                            finally { Arrays.fill(raw, (byte) 0); }
                        }
                        case 7 -> {
                            if (contentUrlData != null) Arrays.fill(contentUrlData, (byte) 0);
                            contentUrlData = reader.readBytes();
                        }
                        case 8 -> mentionsCurrentUser = readBoolean(reader);
                        case 9 -> notifyRecipientAnyway = readBoolean(reader);
                        case 10 -> replyToCurrentUser = readBoolean(reader);
                        case 11 -> {
                            long v = reader.readVarint();
                            if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid recipientCount");
                            recipientCount = (int) v;
                        }
                        case 12 -> imageName = reader.readString();
                        case 13 -> systemImage = readBoolean(reader);
                        case 14 -> {
                            long v = reader.readVarint();
                            if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid capability");
                            capability = (int) v;
                        }
                        case 15 -> {
                            if ((tag & 7) == WIRE_LENGTH_DELIMITED) {
                                byte[] packed = reader.readBytes();
                                try {
                                    Reader pr = new Reader(packed);
                                    while (pr.hasRemaining()) {
                                        if (capabilities.size() >= MAX_CAPABILITIES) {
                                            throw new IllegalArgumentException("Too many communicationContext capabilities");
                                        }
                                        long v = pr.readRawVarint();
                                        if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid capability entry");
                                        capabilities.add((int) v);
                                    }
                                } finally { Arrays.fill(packed, (byte) 0); }
                            } else {
                                if (capabilities.size() >= MAX_CAPABILITIES) {
                                    throw new IllegalArgumentException("Too many communicationContext capabilities");
                                }
                                long v = reader.readVarint();
                                if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid capability entry");
                                capabilities.add((int) v);
                            }
                        }
                        default -> reader.skipField(tag);
                    }
                }
                return new CommunicationContext(
                        identifier, bundleIdentifier, associatedObjectUriData, displayName,
                        sender, recipients, contentUrlData, mentionsCurrentUser,
                        notifyRecipientAnyway, replyToCurrentUser, recipientCount,
                        imageName, systemImage, capability, capabilities);
            } finally {
                if (associatedObjectUriData != null) Arrays.fill(associatedObjectUriData, (byte) 0);
                if (contentUrlData != null) Arrays.fill(contentUrlData, (byte) 0);
            }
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
        private Double publicationDate;
        private String dismissalId;
        private String threadId;
        private String attachmentId;
        private boolean suppressDelayForForwardedBulletins;
        private SectionIcon icon;
        private Integer interruptionLevel;
        private CommunicationContext communicationContext;
        private boolean hasSubordinateIcon;

        public Bulletin withImage(byte[] bytes) {
            if (bytes == null || bytes.length < 8 || bytes.length > MAX_IMAGE_BYTES
                    || !(bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8
                    || bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'))
                throw new IllegalArgumentException("Invalid bulletin image");
            image = bytes.clone();
            return this;
        }

        public byte[] image() { return image == null ? null : image.clone(); }

        public String attachmentId() { return attachmentId; }

        public Bulletin withAttachmentId(String attachmentId) {
            requireValidAttachmentId(attachmentId);
            this.attachmentId = attachmentId;
            return this;
        }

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

        public Double publicationDate() {
            return publicationDate;
        }

        public Bulletin withPublicationDate(Double publicationDate) {
            if (publicationDate != null && !Double.isFinite(publicationDate)) {
                throw new IllegalArgumentException("Invalid publicationDate");
            }
            this.publicationDate = publicationDate;
            return this;
        }

        public String dismissalId() {
            return dismissalId;
        }

        public Bulletin withDismissalId(String dismissalId) {
            requireOptionalLength(dismissalId, 1024);
            this.dismissalId = dismissalId;
            return this;
        }

        public String threadId() {
            return threadId;
        }

        public Bulletin withThreadId(String threadId) {
            requireOptionalLength(threadId, 1024);
            this.threadId = threadId;
            return this;
        }

        public boolean suppressDelayForForwardedBulletins() {
            return suppressDelayForForwardedBulletins;
        }

        public Bulletin withSuppressDelayForForwardedBulletins(boolean suppressDelayForForwardedBulletins) {
            this.suppressDelayForForwardedBulletins = suppressDelayForForwardedBulletins;
            return this;
        }

        public SectionIcon icon() {
            return icon;
        }

        public Bulletin withIcon(SectionIcon icon) {
            this.icon = icon;
            return this;
        }

        public Integer interruptionLevel() {
            return interruptionLevel;
        }

        public Bulletin withInterruptionLevel(Integer interruptionLevel) {
            if (interruptionLevel != null
                    && (interruptionLevel < INTERRUPTION_LEVEL_PASSIVE || interruptionLevel > INTERRUPTION_LEVEL_CRITICAL)) {
                throw new IllegalArgumentException("Invalid interruptionLevel");
            }
            this.interruptionLevel = interruptionLevel;
            return this;
        }

        public CommunicationContext communicationContext() {
            return communicationContext;
        }

        public Bulletin withCommunicationContext(CommunicationContext communicationContext) {
            this.communicationContext = communicationContext;
            return this;
        }

        public boolean hasSubordinateIcon() {
            return hasSubordinateIcon;
        }

        public Bulletin withHasSubordinateIcon(boolean hasSubordinateIcon) {
            this.hasSubordinateIcon = hasSubordinateIcon;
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

            // Field 0x12 (18): publicationDate (fixed64 double seconds since 1970)
            if (publicationDate != null) {
                writeTag(out, 18, WIRE_FIXED64);
                writeFixed64(out, Double.doubleToRawLongBits(publicationDate));
            }

            // Field 0x13 (19): IncludesSound
            writeTag(out, 19, WIRE_VARINT);
            writeVarint(out, includesSound ? 1 : 0);

            // Field 0x18 (24): SoundAlertType
            writeTag(out, 24, WIRE_VARINT);
            writeVarint(out, soundAlertType);

            // Field 0x1e (30): turnsOnDisplay
            writeTag(out, 30, WIRE_VARINT);
            writeVarint(out, turnsOnDisplay ? 1 : 0);

            if (dismissalId != null) writeStringField(out, 32, dismissalId);
            if (threadId != null) writeStringField(out, 39, threadId);
            if (attachmentId != null) writeStringField(out, 40, attachmentId);
            if (replyToken != null) writeStringField(out, 43, replyToken);
            if (suppressDelayForForwardedBulletins) {
                writeTag(out, 50, WIRE_VARINT);
                writeVarint(out, 1);
            }
            if (icon != null) writeBytesField(out, 51, icon.encode());
            if (interruptionLevel != null) {
                writeTag(out, 56, WIRE_VARINT);
                writeVarint(out, interruptionLevel);
            }
            if (communicationContext != null) writeBytesField(out, 58, communicationContext.encode());
            if (hasSubordinateIcon) {
                writeTag(out, 62, WIRE_VARINT);
                writeVarint(out, 1);
            }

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
            Double decodedPublicationDate = null;
            String decodedDismissalId = null;
            String decodedThreadId = null;
            String decodedAttachmentId = null;
            boolean decodedSuppressDelay = false;
            SectionIcon decodedIcon = null;
            Integer decodedInterruptionLevel = null;
            CommunicationContext decodedCommContext = null;
            boolean decodedHasSubordinateIcon = false;
            TextInputAction decodedReply = null;
            List<SupplementaryAction> decodedActions = new ArrayList<>();

            try {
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
                        case 8 -> {
                            if (image != null) Arrays.fill(image, (byte) 0);
                            image = reader.readBytes();
                        }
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
                        case 18 -> {
                            double d = Double.longBitsToDouble(reader.readFixed64());
                            if (!Double.isFinite(d)) throw new IllegalArgumentException("Invalid publicationDate");
                            decodedPublicationDate = d;
                        }
                        case 19 -> sound = reader.readVarint() != 0;
                        case 24 -> alertType = (int) reader.readVarint();
                        case 30 -> decodedTurnsOnDisplay = reader.readVarint() != 0;
                        case 32 -> decodedDismissalId = reader.readString();
                        case 39 -> decodedThreadId = reader.readString();
                        case 40 -> decodedAttachmentId = reader.readString();
                        case 43 -> repToken = reader.readString();
                        case 50 -> decodedSuppressDelay = readBoolean(reader);
                        case 51 -> {
                            byte[] rawIcon = reader.readBytes();
                            try { decodedIcon = SectionIcon.decode(rawIcon); }
                            finally { Arrays.fill(rawIcon, (byte) 0); }
                        }
                        case 56 -> {
                            long level = reader.readVarint();
                            if (level < INTERRUPTION_LEVEL_PASSIVE || level > INTERRUPTION_LEVEL_CRITICAL) {
                                throw new IllegalArgumentException("Invalid interruptionLevel");
                            }
                            decodedInterruptionLevel = (int) level;
                        }
                        case 58 -> {
                            byte[] rawCtx = reader.readBytes();
                            try { decodedCommContext = CommunicationContext.decode(rawCtx); }
                            finally { Arrays.fill(rawCtx, (byte) 0); }
                        }
                        case 62 -> decodedHasSubordinateIcon = readBoolean(reader);
                        default -> reader.skipField(tag);
                    }
                }
                Bulletin bulletin = new Bulletin(bId, sId, sDisplayName, t, sub, msg, pubId, recId, repToken, sound, alertType, ts)
                        .withFeed(decodedFeed)
                        .withSectionSubtype(decodedSubtype)
                        .withPublicationDate(decodedPublicationDate)
                        .withDismissalId(decodedDismissalId)
                        .withThreadId(decodedThreadId)
                        .withAttachmentId(decodedAttachmentId)
                        .withSuppressDelayForForwardedBulletins(decodedSuppressDelay)
                        .withIcon(decodedIcon)
                        .withInterruptionLevel(decodedInterruptionLevel)
                        .withCommunicationContext(decodedCommContext)
                        .withHasSubordinateIcon(decodedHasSubordinateIcon);
                if (image != null && attachmentType == 1) {
                    bulletin.withImage(image);
                }
                if (decodedTurnsOnDisplay != null) bulletin.withTurnsOnDisplay(decodedTurnsOnDisplay);
                if (decodedReply != null) bulletin.withTextInputAction(decodedReply);
                for (SupplementaryAction action : decodedActions) bulletin.addSupplementaryAction(action);
                return bulletin;
            } finally {
                if (image != null) Arrays.fill(image, (byte) 0);
            }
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
        if (request.bulletin == null) return payload;
        boolean changed = false;
        if (request.bulletin.image != null) {
            Arrays.fill(request.bulletin.image, (byte) 0);
            request.bulletin.image = null;
            changed = true;
        }
        if (request.bulletin.attachmentId != null) {
            request.bulletin.attachmentId = null;
            changed = true;
        }
        return changed ? request.encode() : payload;
    }

    /**
     * Resource transfer wire shape used for bulletin attachments. Verified watchOS receivers set
     * {@code resumeResourceTransfers = YES}, strip the leading 0x01 marker, then decompress the
     * bplist header before locating the attachment file.
     */
    enum ImageTransferMode {
        /** Native modern framing: marker 0x01 followed by a gzip-compressed bplist header. */
        TYPE01_GZIP,
        /** Legacy raw bplist header with a big-endian 64-bit offset prefix on the first chunk. */
        LEGACY_BPLIST
    }

    /** Inline bytes are durable IPC storage; modern Watch rendering needs an IDS file first. */
    static ImageTransfer prepareImageTransfer(byte[] request, BulletinTransportSession session, boolean resumable) {
        return prepareImageTransfer(
                request,
                session,
                resumable ? ImageTransferMode.TYPE01_GZIP : ImageTransferMode.LEGACY_BPLIST);
    }

    static ImageTransfer prepareImageTransfer(
            byte[] request,
            BulletinTransportSession session,
            ImageTransferMode mode) {
        if (mode == null) throw new IllegalArgumentException("Missing image transfer mode");
        Reader reader = new Reader(request);
        byte[] bulletinBytes = null;
        Bulletin bulletin = null;
        byte[] image = null, chunk = null, changed = null, identified = null, resource = null, finalRequest = null;
        Map<String, Object> previewMetadata = null;
        boolean success = false;
        try {
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                if (tag >>> 3 == 1) {
                    if (bulletinBytes != null) throw new IllegalArgumentException("Duplicate bulletin");
                    bulletinBytes = reader.readBytes();
                } else reader.skipField(tag);
            }
            if (bulletinBytes == null) return null;
            bulletin = Bulletin.decode(bulletinBytes);
            image = bulletin.image();
            if (image == null) return null;
            String attachmentId = bulletin.attachmentId();
            requireValidAttachmentId(attachmentId);
            if (attachmentId == null || attachmentId.isEmpty()) {
                attachmentId = UUID.nameUUIDFromBytes(
                                ("attachment:" + bulletin.bulletinId).getBytes(StandardCharsets.UTF_8))
                        .toString()
                        .toUpperCase(java.util.Locale.ROOT);
            }
            String path = "/tmp/" + attachmentId + (image[0] == (byte) 0x89 ? ".png" : ".jpg");
            // iOS17 attachmentKey:nil = sectionID--publisherMatchID. Type1 is attachment file.
            boolean resumable = mode == ImageTransferMode.TYPE01_GZIP;
            chunk = resumable ? image.clone() : ByteBuffer.allocate(8 + image.length).putLong(0).put(image).array();
            Map<String, Object> urlMetadata = Map.of(
                    "BLTFileURLType", 1,
                    "BLTFileURLKey", bulletin.sectionId + "--" + bulletin.publisherBulletinId);

            // Encode once from a non-consuming preview and advance the shared Bulletin sequence
            // only after validation and ImageTransfer construction succeed.
            previewMetadata = session.previewFileMetadata(urlMetadata);
            resource = encodeImageResource(image.length, path, chunk, previewMetadata, resumable);
            if (resource.length > MAX_IMAGE_RESOURCE_BYTES) {
                throw new IllegalArgumentException("Bulletin image resource exceeds limit");
            }
            changed = replaceBytesField(
                    bulletinBytes,
                    8,
                    33,
                    ("file://" + path).getBytes(StandardCharsets.UTF_8));
            identified = replaceBytesField(
                    changed,
                    40,
                    40,
                    attachmentId.getBytes(StandardCharsets.UTF_8));
            finalRequest = replaceBytesField(request, 1, 1, identified);
            ImageTransfer transfer = new ImageTransfer(finalRequest, resource, mode);
            session.advanceFileMetadataSequence();
            success = true;
            return transfer;
        } finally {
            if (bulletinBytes != null) Arrays.fill(bulletinBytes, (byte) 0);
            if (bulletin != null && bulletin.image != null) {
                Arrays.fill(bulletin.image, (byte) 0);
                bulletin.image = null;
            }
            if (image != null) Arrays.fill(image, (byte) 0);
            if (chunk != null) Arrays.fill(chunk, (byte) 0);
            if (changed != null) Arrays.fill(changed, (byte) 0);
            if (identified != null) Arrays.fill(identified, (byte) 0);
            if (previewMetadata != null && previewMetadata.get("t") instanceof byte[] t) {
                Arrays.fill(t, (byte) 0);
            }
            if (!success) {
                if (resource != null) Arrays.fill(resource, (byte) 0);
                if (finalRequest != null) Arrays.fill(finalRequest, (byte) 0);
            }
        }
    }

    private static byte[] encodeImageResource(
            int imageLength,
            String path,
            byte[] chunk,
            Map<String, Object> metadata,
            boolean resumable) {
        byte[] header = AppleBinaryPropertyList.encode(Map.of(
                "ids-message-resource-transfer-total-bytes", imageLength,
                "ids-message-resource-transfer-url", path,
                "ids-message-resource-transfer-data", chunk,
                "ids-message-resource-transfer-expiry-date",
                (System.currentTimeMillis() + 60_000) / 1000.0 - 978307200.0,
                "ids-message-resource-transfer-metadata", metadata));
        if (!resumable) {
            return header;
        }
        try {
            var compressed = new ByteArrayOutputStream();
            compressed.write(1);
            try (var gzip = new java.util.zip.GZIPOutputStream(compressed)) {
                gzip.write(header);
            }
            return compressed.toByteArray();
        } catch (java.io.IOException failed) {
            throw new IllegalStateException(failed);
        } finally {
            Arrays.fill(header, (byte) 0);
        }
    }

    private static void requireValidAttachmentId(String attachmentId) {
        if (attachmentId == null) return;
        if (attachmentId.isEmpty() || attachmentId.length() > 128
                || attachmentId.contains("..") || attachmentId.endsWith(".")) {
            throw new IllegalArgumentException("Invalid bulletin attachment ID");
        }
        for (int i = 0; i < attachmentId.length(); i++) {
            char c = attachmentId.charAt(i);
            boolean valid = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            if (!valid) {
                throw new IllegalArgumentException("Invalid bulletin attachment ID");
            }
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

    record ImageTransfer(byte[] request, byte[] resource, ImageTransferMode mode) implements AutoCloseable {
        boolean compressed() { return mode == ImageTransferMode.TYPE01_GZIP; }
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
                    case 1 -> {
                        byte[] bulletinBytes = reader.readBytes();
                        try { b = Bulletin.decode(bulletinBytes); }
                        finally { Arrays.fill(bulletinBytes, (byte) 0); }
                    }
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

    static final class MalformedActionInfoException extends IllegalArgumentException {
        MalformedActionInfoException(String message) { super(message); }
        MalformedActionInfoException(String message, Throwable cause) { super(message, cause); }
    }

    private record ParsedActionInfo(String replyText, boolean valid, boolean hasTypedTextKey) { }

    static byte[] encodeActionInfo(Map<String, Object> context) {
        ByteArrayOutputStream actionInfo = new ByteArrayOutputStream();
        if (context != null) {
            byte[] encoded = AppleBinaryPropertyList.encode(context);
            try {
                writeBytesField(actionInfo, 4, encoded);
            } finally { Arrays.fill(encoded, (byte) 0); }
        }
        return actionInfo.toByteArray();
    }

    private static ParsedActionInfo parseActionInfo(byte[] raw) {
        Reader r;
        try {
            r = new Reader(raw);
        } catch (IllegalArgumentException invalid) {
            throw new MalformedActionInfoException("Invalid actionInfo size", invalid);
        }
        String text = null;
        boolean contextSeen = false;
        boolean contextNullsSeen = false;
        boolean valid = true;
        boolean hasTypedTextKey = false;
        while (r.hasRemaining()) {
            int tag;
            try {
                tag = r.readTag();
            } catch (IllegalArgumentException invalid) {
                throw new MalformedActionInfoException("Invalid actionInfo protobuf", invalid);
            }
            int field = tag >>> 3;
            if (field == 4) {
                if (contextSeen) throw new MalformedActionInfoException("Duplicate action context");
                contextSeen = true;
                byte[] context;
                try {
                    context = r.readBytes();
                } catch (IllegalArgumentException invalid) {
                    throw new MalformedActionInfoException("Truncated action context", invalid);
                }
                try {
                    Object decoded;
                    try {
                        decoded = AppleBinaryPropertyList.decode(context);
                    } catch (IllegalArgumentException invalid) {
                        throw new MalformedActionInfoException("Invalid action context bplist", invalid);
                    }
                    if (!(decoded instanceof Map<?, ?> root)) {
                        valid = false;
                    } else if (root.containsKey("userResponseInfo")) {
                        Object responseObj = root.get("userResponseInfo");
                        if (responseObj instanceof Map<?, ?> response) {
                            if (response.containsKey("UIUserNotificationActionResponseTypedTextKey")) {
                                hasTypedTextKey = true;
                                Object typed = response.get("UIUserNotificationActionResponseTypedTextKey");
                                if (typed instanceof String reply) {
                                    if (reply.length() > 4096) {
                                        throw new MalformedActionInfoException("Reply too long");
                                    }
                                    text = reply;
                                } else {
                                    valid = false;
                                }
                            }
                        } else {
                            valid = false;
                        }
                    }
                } finally { Arrays.fill(context, (byte) 0); }
            } else if (field == 5) {
                if (contextNullsSeen) throw new MalformedActionInfoException("Duplicate action contextNulls");
                contextNullsSeen = true;
                byte[] contextNulls;
                try {
                    contextNulls = r.readBytes();
                } catch (IllegalArgumentException invalid) {
                    throw new MalformedActionInfoException("Truncated action contextNulls", invalid);
                }
                try {
                    AppleBinaryPropertyList.decode(contextNulls);
                } catch (IllegalArgumentException invalid) {
                    throw new MalformedActionInfoException("Invalid action contextNulls bplist", invalid);
                } finally { Arrays.fill(contextNulls, (byte) 0); }
            } else {
                try {
                    r.skipField(tag);
                } catch (IllegalArgumentException invalid) {
                    throw new MalformedActionInfoException("Invalid actionInfo unknown field", invalid);
                }
                valid = false;
            }
        }
        return new ParsedActionInfo(text, valid, hasTypedTextKey);
    }

    /** BLTPBHandleAcknowledgeActionRequest (protobuf type 5, Watch -> Phone). */
    public static final class AcknowledgeActionRequest {
        public final String publisherBulletinId;
        public final String recordId;
        public final String sectionId;
        public final boolean hasActionInfo;
        public final boolean actionInfoValid;

        public AcknowledgeActionRequest(String publisherBulletinId, String recordId, String sectionId) {
            this(publisherBulletinId, recordId, sectionId, false, true);
        }

        public AcknowledgeActionRequest(
                String publisherBulletinId,
                String recordId,
                String sectionId,
                boolean hasActionInfo,
                boolean actionInfoValid) {
            this.publisherBulletinId = publisherBulletinId;
            this.recordId = recordId;
            this.sectionId = sectionId;
            this.hasActionInfo = hasActionInfo;
            this.actionInfoValid = actionInfoValid;
        }

        public byte[] encode() {
            return encode(null);
        }

        public byte[] encode(Map<String, Object> actionContext) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (publisherBulletinId != null) writeStringField(out, 1, publisherBulletinId);
            if (recordId != null) writeStringField(out, 2, recordId);
            if (sectionId != null) writeStringField(out, 3, sectionId);
            if (actionContext != null) {
                byte[] info = encodeActionInfo(actionContext);
                try { writeBytesField(out, 4, info); }
                finally { Arrays.fill(info, (byte) 0); }
            }
            return out.toByteArray();
        }

        public static AcknowledgeActionRequest decode(byte[] data) {
            Reader reader = new Reader(data);
            String pubId = null;
            String recId = null;
            String sId = null;
            boolean actionInfoSeen = false;
            boolean actionInfoValid = true;
            int seen = 0;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                if (field >= 1 && field <= 4) {
                    if ((seen & (1 << field)) != 0) {
                        if (field == 4) throw new MalformedActionInfoException("Duplicate actionInfo");
                        throw new IllegalArgumentException("Duplicate acknowledge action field");
                    }
                    seen |= 1 << field;
                }
                switch (field) {
                    case 1 -> pubId = reader.readString();
                    case 2 -> recId = reader.readString();
                    case 3 -> sId = reader.readString();
                    case 4 -> {
                        actionInfoSeen = true;
                        byte[] raw = reader.readBytes();
                        try {
                            ParsedActionInfo parsed = parseActionInfo(raw);
                            actionInfoValid = parsed.valid();
                        } finally { Arrays.fill(raw, (byte) 0); }
                    }
                    default -> reader.skipField(tag);
                }
            }
            return new AcknowledgeActionRequest(pubId, recId, sId, actionInfoSeen, actionInfoValid);
        }
    }

    /** BLTPBHandleSnoozeActionRequest (protobuf type 6, Watch -> Phone). */
    public static final class SnoozeActionRequest {
        public final String publisherBulletinId;
        public final String recordId;
        public final String sectionId;
        public final boolean hasActionInfo;
        public final boolean actionInfoValid;

        public SnoozeActionRequest(String publisherBulletinId, String recordId, String sectionId) {
            this(publisherBulletinId, recordId, sectionId, false, true);
        }

        public SnoozeActionRequest(
                String publisherBulletinId,
                String recordId,
                String sectionId,
                boolean hasActionInfo,
                boolean actionInfoValid) {
            this.publisherBulletinId = publisherBulletinId;
            this.recordId = recordId;
            this.sectionId = sectionId;
            this.hasActionInfo = hasActionInfo;
            this.actionInfoValid = actionInfoValid;
        }

        public byte[] encode() {
            return encode(null);
        }

        public byte[] encode(Map<String, Object> actionContext) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (publisherBulletinId != null) writeStringField(out, 1, publisherBulletinId);
            if (recordId != null) writeStringField(out, 2, recordId);
            if (sectionId != null) writeStringField(out, 3, sectionId);
            if (actionContext != null) {
                byte[] info = encodeActionInfo(actionContext);
                try { writeBytesField(out, 4, info); }
                finally { Arrays.fill(info, (byte) 0); }
            }
            return out.toByteArray();
        }

        public static SnoozeActionRequest decode(byte[] data) {
            Reader reader = new Reader(data);
            String pubId = null;
            String recId = null;
            String sId = null;
            boolean actionInfoSeen = false;
            boolean actionInfoValid = true;
            int seen = 0;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                if (field >= 1 && field <= 4) {
                    if ((seen & (1 << field)) != 0) {
                        if (field == 4) throw new MalformedActionInfoException("Duplicate actionInfo");
                        throw new IllegalArgumentException("Duplicate snooze action field");
                    }
                    seen |= 1 << field;
                }
                switch (field) {
                    case 1 -> pubId = reader.readString();
                    case 2 -> recId = reader.readString();
                    case 3 -> sId = reader.readString();
                    case 4 -> {
                        actionInfoSeen = true;
                        byte[] raw = reader.readBytes();
                        try {
                            ParsedActionInfo parsed = parseActionInfo(raw);
                            actionInfoValid = parsed.valid();
                        } finally { Arrays.fill(raw, (byte) 0); }
                    }
                    default -> reader.skipField(tag);
                }
            }
            return new SnoozeActionRequest(pubId, recId, sId, actionInfoSeen, actionInfoValid);
        }
    }

    public static final class SupplementaryActionRequest {
        public final String identifier;
        public final String publisherBulletinId;
        public final String recordId;
        public final String sectionId;
        public final String replyText;
        public final boolean hasActionInfo;
        public final boolean actionInfoValid;
        public final boolean hasTypedTextKey;

        public SupplementaryActionRequest(
                String identifier,
                String publisherBulletinId,
                String recordId,
                String sectionId,
                String replyText) {
            this(identifier, publisherBulletinId, recordId, sectionId, replyText, replyText != null, true, replyText != null);
        }

        public SupplementaryActionRequest(
                String identifier,
                String publisherBulletinId,
                String recordId,
                String sectionId,
                String replyText,
                boolean hasActionInfo) {
            this(identifier, publisherBulletinId, recordId, sectionId, replyText, hasActionInfo, true, replyText != null);
        }

        SupplementaryActionRequest(
                String identifier,
                String publisherBulletinId,
                String recordId,
                String sectionId,
                String replyText,
                boolean hasActionInfo,
                boolean actionInfoValid,
                boolean hasTypedTextKey) {
            this.identifier = identifier;
            this.publisherBulletinId = publisherBulletinId;
            this.recordId = recordId;
            this.sectionId = sectionId;
            this.replyText = replyText;
            this.hasActionInfo = hasActionInfo;
            this.actionInfoValid = actionInfoValid;
            this.hasTypedTextKey = hasTypedTextKey;
        }

        public byte[] encode() {
            return encodeWithContext(replyText != null
                    ? Map.of("userResponseInfo", Map.of("UIUserNotificationActionResponseTypedTextKey", replyText))
                    : null);
        }

        public byte[] encodeWithContext(Map<String, Object> actionContext) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (identifier != null) writeStringField(out, 1, identifier);
            if (publisherBulletinId != null) writeStringField(out, 2, publisherBulletinId);
            if (recordId != null) writeStringField(out, 3, recordId);
            if (sectionId != null) writeStringField(out, 4, sectionId);
            if (actionContext != null) {
                byte[] info = encodeActionInfo(actionContext);
                try { writeBytesField(out, 5, info); }
                finally { Arrays.fill(info, (byte) 0); }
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
            boolean actionInfoValid = true;
            boolean hasTypedTextKey = false;

            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                int field = tag >>> 3;
                switch (field) {
                    case 1 -> id = reader.readString();
                    case 2 -> pubId = reader.readString();
                    case 3 -> recId = reader.readString();
                    case 4 -> sId = reader.readString();
                    case 5 -> {
                        if (actionInfoSeen) throw new MalformedActionInfoException("Duplicate actionInfo");
                        actionInfoSeen = true;
                        byte[] raw = reader.readBytes();
                        try {
                            ParsedActionInfo parsed = parseActionInfo(raw);
                            text = parsed.replyText();
                            actionInfoValid = parsed.valid();
                            hasTypedTextKey = parsed.hasTypedTextKey();
                        } finally { Arrays.fill(raw, (byte) 0); }
                    }
                    default -> reader.skipField(tag);
                }
            }
            return new SupplementaryActionRequest(
                    id, pubId, recId, sId, text, actionInfoSeen, actionInfoValid, hasTypedTextKey);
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
        public static final int MAX_IMAGE_BYTES = 65_536;
        public SectionIconVariant {
            if (imageData != null) imageData = imageData.clone();
        }
        @Override
        public byte[] imageData() {
            return imageData == null ? null : imageData.clone();
        }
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
            try {
                while (reader.hasRemaining()) {
                    int tag = reader.readTag();
                    switch (tag >>> 3) {
                        case 1 -> {
                            long v = reader.readVarint();
                            if (v < 0 || v > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid icon format");
                            format = (int) v;
                        }
                        case 2 -> {
                            if (imageData != null) Arrays.fill(imageData, (byte) 0);
                            imageData = reader.readBytes();
                        }
                        case 3 -> precomposed = readBoolean(reader);
                        default -> reader.skipField(tag);
                    }
                }
                if (format < 0 || imageData == null || imageData.length < 1 || imageData.length > MAX_IMAGE_BYTES) {
                    throw new IllegalArgumentException("Invalid section icon variant");
                }
                return new SectionIconVariant(format, imageData, precomposed);
            } finally {
                if (imageData != null) Arrays.fill(imageData, (byte) 0);
            }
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
                    byte[] raw = reader.readBytes();
                    try { variants.add(SectionIconVariant.decode(raw)); }
                    finally { Arrays.fill(raw, (byte) 0); }
                } else {
                    reader.skipField(tag);
                }
            }
            if (variants.isEmpty()) throw new IllegalArgumentException("Missing section icon variants");
            return new SectionIcon(List.copyOf(variants));
        }
    }

    /** BLTPBSectionInfo synced over com.apple.private.alloy.bulletindistributor.settings. */
    public record SectionInfo(
            String sectionId,
            String displayName,
            boolean allowsNotifications,
            SectionIcon icon,
            boolean iconsStripped,
            Boolean phoneAllowsNotifications,
            Integer groupingSetting,
            Integer authorizationStatus,
            Integer phoneAuthorizationStatus,
            Integer lockScreenSetting,
            Integer notificationCenterSetting) {

        public SectionInfo(String sectionId, String displayName, boolean allowsNotifications, SectionIcon icon) {
            this(sectionId, displayName, allowsNotifications, icon,
                    false, null, null, null, null, null, null);
        }

        public byte[] encode() {
            if (sectionId == null || sectionId.isBlank() || sectionId.length() > 256
                    || displayName == null || displayName.isBlank() || displayName.length() > 256) {
                throw new IllegalArgumentException("Invalid section info");
            }
            if (iconsStripped && icon != null) {
                throw new IllegalArgumentException("SectionInfo cannot set iconsStripped alongside icon");
            }
            validateOptionalRange(groupingSetting, GROUPING_DEFAULT, GROUPING_OFF, "groupingSetting");
            validateOptionalRange(authorizationStatus, 0, 4, "authorizationStatus");
            validateOptionalRange(phoneAuthorizationStatus, 0, 4, "phoneAuthorizationStatus");
            validateOptionalRange(lockScreenSetting, 0, 2, "lockScreenSetting");
            validateOptionalRange(notificationCenterSetting, 0, 2, "notificationCenterSetting");
            boolean phoneAllows = phoneAllowsNotifications != null ? phoneAllowsNotifications : allowsNotifications;
            int grouping = groupingSetting != null ? groupingSetting : GROUPING_DEFAULT;
            int auth = authorizationStatus != null ? authorizationStatus : (allowsNotifications ? 2 : 1);
            int phoneAuth = phoneAuthorizationStatus != null ? phoneAuthorizationStatus : (phoneAllows ? 2 : 1);
            int lockScreen = lockScreenSetting != null ? lockScreenSetting : 2;
            int ncSetting = notificationCenterSetting != null ? notificationCenterSetting : 2;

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
            if (iconsStripped) {
                writeTag(out, 23, WIRE_VARINT); writeVarint(out, 1); // iconsStripped
            }
            writeTag(out, 24, WIRE_VARINT); writeVarint(out, phoneAllows ? 1 : 0); // phoneAllowsNotifications
            writeTag(out, 26, WIRE_VARINT); writeVarint(out, grouping); // groupingSetting
            writeTag(out, 28, WIRE_VARINT); writeVarint(out, auth); // authorizationStatus
            writeTag(out, 29, WIRE_VARINT); writeVarint(out, phoneAuth); // phoneAuthorizationStatus
            writeTag(out, 30, WIRE_VARINT); writeVarint(out, lockScreen); // lockScreenSetting
            writeTag(out, 31, WIRE_VARINT); writeVarint(out, ncSetting); // notificationCenterSetting
            return out.toByteArray();
        }
        public static SectionInfo decode(byte[] data) {
            Reader reader = new Reader(data);
            String sId = null;
            String dName = null;
            Boolean allows = null;
            SectionIcon icon = null;
            boolean iconsStripped = false;
            Boolean phoneAllows = null;
            Integer grouping = null;
            Integer authStatus = null;
            Integer phoneAuthStatus = null;
            Integer lockScreen = null;
            Integer ncSetting = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> sId = reader.readString();
                    case 13 -> allows = readBoolean(reader);
                    case 15 -> dName = reader.readString();
                    case 22 -> {
                        byte[] raw = reader.readBytes();
                        try { icon = SectionIcon.decode(raw); }
                        finally { Arrays.fill(raw, (byte) 0); }
                    }
                    case 23 -> iconsStripped = readBoolean(reader);
                    case 24 -> phoneAllows = readBoolean(reader);
                    case 26 -> grouping = readBoundedInt(reader, GROUPING_DEFAULT, GROUPING_OFF, "groupingSetting");
                    case 28 -> authStatus = readBoundedInt(reader, 0, 4, "authorizationStatus");
                    case 29 -> phoneAuthStatus = readBoundedInt(reader, 0, 4, "phoneAuthorizationStatus");
                    case 30 -> lockScreen = readBoundedInt(reader, 0, 2, "lockScreenSetting");
                    case 31 -> ncSetting = readBoundedInt(reader, 0, 2, "notificationCenterSetting");
                    default -> reader.skipField(tag);
                }
            }
            return new SectionInfo(sId, dName, allows == null || allows, icon,
                    iconsStripped, phoneAllows, grouping, authStatus, phoneAuthStatus, lockScreen, ncSetting);
        }
    }

    /** BLTPBSetSectionInfoRequest (protobuf type 13 on bulletindistributor.settings). */
    public record SetSectionInfoRequest(SectionInfo sectionInfo) {
        public static final int MAX_BYTES = 131_072;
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
                if ((tag >>> 3) == 1) {
                    if (info != null) throw new IllegalArgumentException("Duplicate sectionInfo");
                    byte[] raw = reader.readBytes();
                    try { info = SectionInfo.decode(raw); }
                    finally { Arrays.fill(raw, (byte) 0); }
                } else {
                    reader.skipField(tag);
                }
            }
            if (info == null || info.sectionId() == null || info.sectionId().isBlank() || info.sectionId().length() > 256
                    || info.displayName() == null || info.displayName().isBlank() || info.displayName().length() > 256) {
                throw new IllegalArgumentException("Missing section identity");
            }
            return new SetSectionInfoRequest(info);
        }
    }

    /** BLTPBSetSectionInfoResponse (protobuf type 13 response on bulletindistributor.settings). */
    public record SetSectionInfoResponse() {
        private static final int MAX_BYTES = 1024;
        public byte[] encode() {
            return new byte[0];
        }
        public static SetSectionInfoResponse decodeExact(byte[] data) {
            if (data == null || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid SetSectionInfoResponse size");
            }
            Reader reader = new Reader(data);
            while (reader.hasRemaining()) {
                reader.skipField(reader.readTag());
            }
            return new SetSectionInfoResponse();
        }
    }

    /** BLTPBRemoveSectionRequest (protobuf type 19 on bulletindistributor.settings). */
    public record RemoveSectionRequest(String sectionId) {
        private static final int MAX_BYTES = 4096;
        public byte[] encode() {
            requireSectionId(sectionId);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeStringField(out, 1, sectionId);
            return out.toByteArray();
        }
        public static RemoveSectionRequest decodeExact(byte[] data) {
            if (data == null || data.length < 1 || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid RemoveSectionRequest size");
            }
            Reader reader = new Reader(data);
            String sectionId = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                if ((tag >>> 3) == 1) {
                    if (sectionId != null) throw new IllegalArgumentException("Duplicate sectionID");
                    sectionId = reader.readString();
                } else {
                    reader.skipField(tag);
                }
            }
            requireSectionId(sectionId);
            return new RemoveSectionRequest(sectionId);
        }
    }

    /** BLTPBSetNotificationsAlertLevelRequest (protobuf type 20 on bulletindistributor.settings). */
    public record SetNotificationsAlertLevelRequest(int level, String sectionId, boolean mirror) {
        private static final int MAX_BYTES = 4096;
        public byte[] encode() {
            if (level < ALERT_LEVEL_OFF || level > ALERT_LEVEL_NON_CRITICAL) {
                throw new IllegalArgumentException("Invalid alert level");
            }
            requireSectionId(sectionId);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeTag(out, 1, WIRE_VARINT); writeVarint(out, level);
            writeStringField(out, 2, sectionId);
            writeTag(out, 3, WIRE_VARINT); writeVarint(out, mirror ? 1 : 0);
            return out.toByteArray();
        }
        public static SetNotificationsAlertLevelRequest decodeExact(byte[] data) {
            if (data == null || data.length < 1 || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid SetNotificationsAlertLevelRequest size");
            }
            Reader reader = new Reader(data);
            Integer level = null;
            String sectionId = null;
            Boolean mirror = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> {
                        if (level != null) throw new IllegalArgumentException("Duplicate alert level");
                        level = readBoundedInt(reader, ALERT_LEVEL_OFF, ALERT_LEVEL_NON_CRITICAL, "alertLevel");
                    }
                    case 2 -> {
                        if (sectionId != null) throw new IllegalArgumentException("Duplicate sectionID");
                        sectionId = reader.readString();
                    }
                    case 3 -> {
                        if (mirror != null) throw new IllegalArgumentException("Duplicate mirror flag");
                        mirror = readBoolean(reader);
                    }
                    default -> reader.skipField(tag);
                }
            }
            if (level == null) throw new IllegalArgumentException("Missing alert level");
            requireSectionId(sectionId);
            return new SetNotificationsAlertLevelRequest(level, sectionId, Boolean.TRUE.equals(mirror));
        }
    }

    /** BLTPBSetNotificationsGroupingRequest (protobuf type 21 on bulletindistributor.settings). */
    public record SetNotificationsGroupingRequest(int grouping, String sectionId) {
        private static final int MAX_BYTES = 4096;
        public byte[] encode() {
            if (grouping < GROUPING_DEFAULT || grouping > GROUPING_OFF) {
                throw new IllegalArgumentException("Invalid grouping setting");
            }
            requireSectionId(sectionId);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeTag(out, 1, WIRE_VARINT); writeVarint(out, grouping);
            writeStringField(out, 2, sectionId);
            return out.toByteArray();
        }
        public static SetNotificationsGroupingRequest decodeExact(byte[] data) {
            if (data == null || data.length < 1 || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid SetNotificationsGroupingRequest size");
            }
            Reader reader = new Reader(data);
            Integer grouping = null;
            String sectionId = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> {
                        if (grouping != null) throw new IllegalArgumentException("Duplicate grouping");
                        grouping = readBoundedInt(reader, GROUPING_DEFAULT, GROUPING_OFF, "grouping");
                    }
                    case 2 -> {
                        if (sectionId != null) throw new IllegalArgumentException("Duplicate sectionID");
                        sectionId = reader.readString();
                    }
                    default -> reader.skipField(tag);
                }
            }
            if (grouping == null) throw new IllegalArgumentException("Missing grouping");
            requireSectionId(sectionId);
            return new SetNotificationsGroupingRequest(grouping, sectionId);
        }
    }

    /** BLTPBSetNotificationsSoundRequest (protobuf type 22 on bulletindistributor.settings). */
    public record SetNotificationsSoundRequest(int sound, String sectionId) {
        private static final int MAX_BYTES = 4096;
        public byte[] encode() {
            if (sound < SOUND_OFF || sound > SOUND_ON) {
                throw new IllegalArgumentException("Invalid sound setting");
            }
            requireSectionId(sectionId);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeTag(out, 1, WIRE_VARINT); writeVarint(out, sound);
            writeStringField(out, 2, sectionId);
            return out.toByteArray();
        }
        public static SetNotificationsSoundRequest decodeExact(byte[] data) {
            if (data == null || data.length < 1 || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid SetNotificationsSoundRequest size");
            }
            Reader reader = new Reader(data);
            Integer sound = null;
            String sectionId = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> {
                        if (sound != null) throw new IllegalArgumentException("Duplicate sound");
                        sound = readBoundedInt(reader, SOUND_OFF, SOUND_ON, "sound");
                    }
                    case 2 -> {
                        if (sectionId != null) throw new IllegalArgumentException("Duplicate sectionID");
                        sectionId = reader.readString();
                    }
                    default -> reader.skipField(tag);
                }
            }
            if (sound == null) throw new IllegalArgumentException("Missing sound");
            requireSectionId(sectionId);
            return new SetNotificationsSoundRequest(sound, sectionId);
        }
    }

    /** BLTPBSetNotificationsCriticalAlertRequest (protobuf type 23 on bulletindistributor.settings). */
    public record SetNotificationsCriticalAlertRequest(int criticalAlertSetting, String sectionId) {
        private static final int MAX_BYTES = 4096;
        public byte[] encode() {
            if (criticalAlertSetting < CRITICAL_ALERT_NOT_SUPPORTED || criticalAlertSetting > CRITICAL_ALERT_ON) {
                throw new IllegalArgumentException("Invalid criticalAlertSetting");
            }
            requireSectionId(sectionId);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeTag(out, 1, WIRE_VARINT); writeVarint(out, criticalAlertSetting);
            writeStringField(out, 2, sectionId);
            return out.toByteArray();
        }
        public static SetNotificationsCriticalAlertRequest decodeExact(byte[] data) {
            if (data == null || data.length < 1 || data.length > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid SetNotificationsCriticalAlertRequest size");
            }
            Reader reader = new Reader(data);
            Integer criticalAlert = null;
            String sectionId = null;
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                switch (tag >>> 3) {
                    case 1 -> {
                        if (criticalAlert != null) throw new IllegalArgumentException("Duplicate criticalAlertSetting");
                        criticalAlert = readBoundedInt(reader, CRITICAL_ALERT_NOT_SUPPORTED, CRITICAL_ALERT_ON, "criticalAlertSetting");
                    }
                    case 2 -> {
                        if (sectionId != null) throw new IllegalArgumentException("Duplicate sectionID");
                        sectionId = reader.readString();
                    }
                    default -> reader.skipField(tag);
                }
            }
            if (criticalAlert == null) throw new IllegalArgumentException("Missing criticalAlertSetting");
            requireSectionId(sectionId);
            return new SetNotificationsCriticalAlertRequest(criticalAlert, sectionId);
        }
    }

    /**
     * Validated outbound {@code SEND_BULLETIN_SETTINGS:<type>:<base64>} command payload.
     */
    public record ParsedSettingsCommand(int protobufType, byte[] payload) implements AutoCloseable {
        public ParsedSettingsCommand {
            if (payload == null) throw new IllegalArgumentException("Missing settings payload");
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public void close() {
            Arrays.fill(payload, (byte) 0);
        }
    }

    /**
     * Validates an outbound {@code bulletindistributor.settings} protobuf payload for types 19..23.
     */
    public static void validateOutboundSettingsPayload(int protobufType, byte[] payload) {
        switch (protobufType) {
            case TYPE_REMOVE_SECTION -> RemoveSectionRequest.decodeExact(payload);
            case TYPE_SET_NOTIFICATIONS_ALERT_LEVEL -> SetNotificationsAlertLevelRequest.decodeExact(payload);
            case TYPE_SET_NOTIFICATIONS_GROUPING -> SetNotificationsGroupingRequest.decodeExact(payload);
            case TYPE_SET_NOTIFICATIONS_SOUND -> SetNotificationsSoundRequest.decodeExact(payload);
            case TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT -> SetNotificationsCriticalAlertRequest.decodeExact(payload);
            default -> throw new IllegalArgumentException("Unsupported bulletin settings protobuf type");
        }
    }

    /**
     * Formats and validates a {@code SEND_BULLETIN_SETTINGS:<type>:<base64>} command string.
     */
    public static String formatSettingsCommand(int protobufType, byte[] payload) {
        validateOutboundSettingsPayload(protobufType, payload);
        return SETTINGS_COMMAND_PREFIX + protobufType + ":"
                + java.util.Base64.getEncoder().encodeToString(payload);
    }

    /**
     * Parses and fail-closed validates a {@code SEND_BULLETIN_SETTINGS:<type>:<base64>} command string.
     */
    public static ParsedSettingsCommand parseSettingsCommand(String command) {
        if (command == null || !command.startsWith(SETTINGS_COMMAND_PREFIX)) {
            throw new IllegalArgumentException("Invalid bulletin settings command");
        }
        String rest = command.substring(SETTINGS_COMMAND_PREFIX.length());
        int colon = rest.indexOf(':');
        if (colon <= 0 || colon >= rest.length() - 1 || rest.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("Malformed bulletin settings command");
        }
        String typeText = rest.substring(0, colon);
        String encoded = rest.substring(colon + 1);
        if (!typeText.matches("[0-9]{1,3}")
                || encoded.length() > MAX_SETTINGS_COMMAND_BASE64_CHARS
                || !encoded.matches("[A-Za-z0-9+/]+={0,2}")) {
            throw new IllegalArgumentException("Malformed bulletin settings command");
        }
        int type = Integer.parseInt(typeText);
        byte[] decoded = null;
        try {
            decoded = java.util.Base64.getDecoder().decode(encoded);
            validateOutboundSettingsPayload(type, decoded);
            return new ParsedSettingsCommand(type, decoded);
        } finally {
            if (decoded != null) Arrays.fill(decoded, (byte) 0);
        }
    }

    /**
     * Validated fields decoded from a {@code SEND_TEST_BULLETIN:<b64>:<b64>:<b64>:<b64>} command.
     */
    public record ParsedTestBulletinCommand(
            String sectionId,
            String sectionDisplayName,
            String title,
            String body) {}

    /**
     * Parses and fail-closed validates a {@code SEND_TEST_BULLETIN:<b64>:<b64>:<b64>:<b64>} command.
     */
    public static ParsedTestBulletinCommand parseTestBulletinCommand(String command) {
        if (command == null || !command.startsWith(TEST_BULLETIN_COMMAND_PREFIX)
                || command.length() > MAX_TEST_BULLETIN_COMMAND_CHARS
                || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0 || command.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid test bulletin command");
        }
        String rest = command.substring(TEST_BULLETIN_COMMAND_PREFIX.length());
        String[] parts = rest.split(":", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("Malformed test bulletin command");
        }
        String sectionId = decodeStrictBase64Utf8(parts[0], 256, 256, false);
        if (!SAFE_TEST_SECTION_ID.matcher(sectionId).matches()) {
            throw new IllegalArgumentException("Invalid test bulletin sectionId");
        }
        String sectionDisplayName = decodeStrictBase64Utf8(parts[1], 512, 256, false);
        String title = decodeStrictBase64Utf8(parts[2], 1_024, 512, false);
        String body = decodeStrictBase64Utf8(parts[3], 4_096, 2_048, true);
        if (sectionDisplayName.isBlank() || title.isBlank() || body.isBlank()) {
            throw new IllegalArgumentException("Empty test bulletin field");
        }
        return new ParsedTestBulletinCommand(sectionId, sectionDisplayName, title, body);
    }

    private static String decodeStrictBase64Utf8(
            String encoded, int maxBytes, int maxChars, boolean allowNewlines) {
        int maxB64 = ((maxBytes + 2) / 3) * 4;
        if (encoded == null || encoded.isEmpty() || encoded.length() > maxB64
                || (encoded.length() % 4) != 0
                || !STRICT_BASE64.matcher(encoded).matches()) {
            throw new IllegalArgumentException("Malformed base64 command field");
        }
        byte[] bytes = java.util.Base64.getDecoder().decode(encoded);
        try {
            if (bytes.length == 0 || bytes.length > maxBytes) {
                throw new IllegalArgumentException("Decoded field size out of bounds");
            }
            String value = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
            if (value.length() > maxChars) {
                throw new IllegalArgumentException("Field exceeds character limit");
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '\0' || (Character.isISOControl(c) && !(allowNewlines && c == '\n'))) {
                    throw new IllegalArgumentException("Invalid control character in field");
                }
            }
            return value;
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("Invalid UTF-8", invalid);
        } finally {
            Arrays.fill(bytes, (byte) 0);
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

    private static void requireSectionId(String sectionId) {
        if (sectionId == null || sectionId.isBlank() || sectionId.length() > 256) {
            throw new IllegalArgumentException("Invalid sectionID");
        }
    }

    private static void requireOptionalLength(String value, int maxChars) {
        if (value != null && value.length() > maxChars) {
            throw new IllegalArgumentException("Bulletin string field exceeds limit");
        }
    }

    private static void validateOptionalRange(Integer value, int min, int max, String name) {
        if (value != null && (value < min || value > max)) {
            throw new IllegalArgumentException("Invalid " + name);
        }
    }

    private static boolean readBoolean(Reader reader) {
        long value = reader.readVarint();
        if (value != 0 && value != 1) throw new IllegalArgumentException("Invalid boolean varint");
        return value == 1;
    }

    private static int readBoundedInt(Reader reader, int min, int max, String name) {
        long value = reader.readVarint();
        if (value < min || value > max) throw new IllegalArgumentException("Invalid " + name);
        return (int) value;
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

        long readRawVarint() {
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
