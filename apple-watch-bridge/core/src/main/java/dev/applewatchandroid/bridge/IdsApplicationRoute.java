package dev.applewatchandroid.bridge;

/**
 * Proven application-topic routing above the two initial IDS data lanes.
 *
 * <p>Topics are dynamic IDS ServiceMap keys. They do not create independent
 * TCP connections: services with the same priority and protection class share
 * the same canonical Network.framework service-connector connection.</p>
 */
final class IdsApplicationRoute {
    static final String PB_BRIDGE_SERVICE =
            "com.apple.private.alloy.pbbridge";
    static final String PAIRED_SYNC_SERVICE =
            "com.apple.private.alloy.preferencessync.pairedsync";
    static final String PREFERENCE_SYNC_SERVICE =
            "com.apple.private.alloy.preferencessync";
    static final String BULLETIN_DISTRIBUTOR_SERVICE =
            "com.apple.private.alloy.bulletindistributor";
    static final String BULLETIN_SETTINGS_SERVICE =
            "com.apple.private.alloy.bulletindistributor.settings";
    static final String FIND_MY_LOCAL_SERVICE =
            "com.apple.private.alloy.findmylocaldevice";
    static final String HEALTH_SYNC_SERVICE =
            "com.apple.private.alloy.health.sync.classc";
    static final String SMS_SERVICE = "com.apple.private.alloy.sms";
    static final String WATCH_SMS_SERVICE = "com.apple.private.alloy.sms.watch";
    static final String CALL_HISTORY_SYNC_SERVICE = "com.apple.private.alloy.callhistorysync";
    static final String TELEPHONY_SERVICE =
            "com.apple.private.alloy.telephony";
    static final String TIMESYNC_SERVICE =
            "com.apple.private.alloy.timesync";
    static final String CLOCKFACE_SYNC_SERVICE =
            "com.apple.private.alloy.clockface.sync";
    static final String TIMEZONESYNC_SERVICE =
            "com.apple.private.alloy.timezonesync";
    static final String APP_SYNC_CONDUIT_SERVICE =
            "com.apple.private.alloy.appsyncconduit.v2";
    static final String APP_SYNC_CONDUIT_LEGACY_SERVICE =
            "com.apple.private.alloy.appsyncconduit";
    static final String WATCH_CONNECTIVITY_SERVICE =
            "com.apple.private.alloy.watchconnectivity";
    static final String WATCH_CONNECTIVITY_CLASSD_SERVICE =
            "com.apple.private.alloy.watchconnectivity.classd";
    static final String ANISETTE_SERVICE =
            "com.apple.private.alloy.anisette";
    static final String ACCOUNTS_SYNC_SERVICE =
            "com.apple.private.alloy.accountssync";
    static final String PASSBOOK_GENERAL_SERVICE =
            "com.apple.private.alloy.passbook.general";
    static final String PASSBOOK_PROVISIONING_SERVICE =
            "com.apple.private.alloy.passbook.provisioning";
    static final int MAX_WATCH_CONNECTIVITY_SUBSERVICE_LENGTH = 180;
    private static final java.util.regex.Pattern WATCH_CONNECTIVITY_SUBSERVICE_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+$");

    final String topic;
    final int idsPriority;
    static final String SIRI_DEVICE_SERVICE = "com.apple.private.alloy.siri.device";

    final int idsProtectionClass;
    final String utunConnectionName;
    final IdsServiceConnectorName serviceConnectorName;
    final IdsIpsecServiceRoute ipsecRoute;

    private IdsApplicationRoute(
            String topic,
            int idsProtectionClass) {
        this(topic, idsProtectionClass,
                NativeAddressBookSyncCodec.TOPIC.equals(topic) || CALL_HISTORY_SYNC_SERVICE.equals(topic)
                        ? IdsUtunConnectionName.PRIORITY_DEFAULT : IdsUtunConnectionName.PRIORITY_URGENT);
    }

    private IdsApplicationRoute(String topic, int idsProtectionClass, int priority) {
        this.topic = topic;
        idsPriority = priority;
        this.idsProtectionClass =
                idsProtectionClass;
        utunConnectionName =
                IdsUtunConnectionName
                        .defaultPaired(
                                idsPriority,
                                idsProtectionClass);
        serviceConnectorName =
                IdsServiceConnectorName
                        .localDelivery(
                                utunConnectionName);
        ipsecRoute =
                IdsIpsecServiceRoute
                        .localDelivery(
                                serviceConnectorName);
    }

    static boolean isAppSyncConduitTopic(String topic) {
        return APP_SYNC_CONDUIT_SERVICE.equals(topic)
                || APP_SYNC_CONDUIT_LEGACY_SERVICE.equals(topic);
    }

    static IdsApplicationRoute counterpartCatalog() {
        return new IdsApplicationRoute(APP_SYNC_CONDUIT_SERVICE, IdsUtunConnectionName.PROTECTION_CLASS_C,
                IdsUtunConnectionName.PRIORITY_DEFAULT);
    }

    static IdsApplicationRoute counterpartCatalog(String topic) {
        if (!isAppSyncConduitTopic(topic)) {
            throw new IllegalArgumentException("Unknown AppSyncConduit topic: " + topic);
        }
        if (APP_SYNC_CONDUIT_LEGACY_SERVICE.equals(topic)) {
            return new IdsApplicationRoute(
                    APP_SYNC_CONDUIT_LEGACY_SERVICE,
                    IdsUtunConnectionName.PROTECTION_CLASS_D,
                    IdsUtunConnectionName.PRIORITY_DEFAULT);
        }
        return counterpartCatalog();
    }

    static boolean isSmsTopic(String topic) {
        return SMS_SERVICE.equals(topic) || WATCH_SMS_SERVICE.equals(topic);
    }

    static boolean isWatchConnectivityService(String topic) {
        return WATCH_CONNECTIVITY_SERVICE.equals(topic)
                || WATCH_CONNECTIVITY_CLASSD_SERVICE.equals(topic);
    }

    /**
     * Validates a third-party WatchConnectivity {@code subService} wire topic.
     *
     * <p>Accepts strictly reverse-DNS identifiers ({@code <= 180} chars) and hard-rejects
     * {@code com.apple} / {@code com.apple.*} (case-insensitive) as well as all static
     * {@link IdsApplicationRoute} topics.</p>
     */
    static boolean isValidWatchConnectivitySubService(String topic) {
        if (topic == null
                || topic.isEmpty()
                || topic.length() > MAX_WATCH_CONNECTIVITY_SUBSERVICE_LENGTH
                || !WATCH_CONNECTIVITY_SUBSERVICE_PATTERN.matcher(topic).matches()) {
            return false;
        }
        String lower = topic.toLowerCase(java.util.Locale.ROOT);
        if ("com.apple".equals(lower) || lower.startsWith("com.apple.")) {
            return false;
        }
        if (isWatchConnectivityService(topic)) {
            return false;
        }
        try {
            forTopic(topic);
            return false;
        } catch (IllegalArgumentException notStaticRoute) {
            return true;
        }
    }

    static boolean isWatchConnectivityTopic(String topic) {
        return isWatchConnectivityService(topic) || isValidWatchConnectivitySubService(topic);
    }

    static IdsApplicationRoute forTopic(
            String topic) {
        if (NativeMapsCompanionCodec.TOPIC.equals(topic)
                || ACCOUNTS_SYNC_SERVICE.equals(topic)
                || PASSBOOK_GENERAL_SERVICE.equals(topic)) {
            return new IdsApplicationRoute(topic, IdsUtunConnectionName.PROTECTION_CLASS_C, IdsUtunConnectionName.PRIORITY_DEFAULT);
        }
        if (NanoRegistryPropertyCodec
                .CLASS_D_SERVICE
                .equals(
                        topic)
                || PREFERENCE_SYNC_SERVICE.equals(
                        topic)
                || BULLETIN_SETTINGS_SERVICE.equals(
                        topic)
                || NanoSystemSettingsDiagnostics.TOPIC.equals(topic)
                || IdsDeviceInfoExchange.TOPIC.equals(topic)
                || TIMESYNC_SERVICE.equals(topic)
                || TIMEZONESYNC_SERVICE.equals(topic)
                || CLOCKFACE_SYNC_SERVICE.equals(topic)
                || NativePairedUnlockStatus.TOPIC.equals(topic)
                || NativePairedUnlockAction.TOPIC.equals(topic)
                || NativeAutoUnlockWire.KEY_TOPIC.equals(topic)
                || SoftwareUpdateCodec.TOPIC.equals(topic)
                || isSmsTopic(topic)
                || CallRelayCodec.TOPIC.equals(topic)
                || WATCH_CONNECTIVITY_CLASSD_SERVICE.equals(topic)
                || APP_SYNC_CONDUIT_LEGACY_SERVICE.equals(topic)
                || FIND_MY_LOCAL_SERVICE.equals(topic)) {
            return new IdsApplicationRoute(
                    topic,
                    IdsUtunConnectionName
                            .PROTECTION_CLASS_D);
        }
        if (NanoRegistryPropertyCodec
                .CLASS_C_SERVICE
                .equals(
                        topic)
                || PB_BRIDGE_SERVICE.equals(
                        topic)
                // 23S303 sends pairedsync receipts on Urgent-C. The ordinary
                // preferences service has a separate D service definition;
                // do not inherit that lane for the pairedsync service.
                || PAIRED_SYNC_SERVICE.equals(topic)
                || BULLETIN_DISTRIBUTOR_SERVICE.equals(
                        topic)
                || HEALTH_SYNC_SERVICE.equals(
                        topic)
                || NowPlayingCodec.TOPIC.equals(topic)
                || NativeAddressBookSyncCodec.TOPIC.equals(topic)
                || NativeEventKitSyncCodec.TOPIC.equals(topic)
                || NativeEventKitSyncCodec.MUTATION_TOPIC.equals(topic)
                || CALL_HISTORY_SYNC_SERVICE.equals(topic)
                || NativeAutoUnlockEnvelope.TOPIC.equals(topic)
                || WifiNetworkSyncCodec.TOPIC.equals(topic)
                || SIRI_DEVICE_SERVICE.equals(topic)
                || SysdiagnoseArchiveInventory.TOPIC.equals(topic)
                || APP_SYNC_CONDUIT_SERVICE.equals(topic)
                || WATCH_CONNECTIVITY_SERVICE.equals(topic)
                || ANISETTE_SERVICE.equals(topic)
                || PASSBOOK_PROVISIONING_SERVICE.equals(topic)
                || TELEPHONY_SERVICE.equals(
                        topic)) {
            return new IdsApplicationRoute(
                    topic,
                    IdsUtunConnectionName
                            .PROTECTION_CLASS_C);
        }
        throw new IllegalArgumentException(
                "Unknown IDS application topic: " + topic);
    }
}
