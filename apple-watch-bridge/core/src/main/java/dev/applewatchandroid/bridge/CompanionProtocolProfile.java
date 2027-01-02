package dev.applewatchandroid.bridge;

import java.util.UUID;

/** Verified reference profiles, selected by protocol evidence rather than Watch model. */
enum CompanionProtocolProfile {
    // watchOS 6-7 (e.g. 7.6.2 18U80): iOS 26.6 NanoRegistry EOL anchors place watchOS 6.3 at 14
    // and 8.8.1 at 18; wos762 identityservicesd (0x30f790, 0x216114) uses serviceMin >= 3 and <=
    // checks, lacks capability bit 0x800, and ignores unknown control message 0x0d (DirectMsgInfo).
    IOS_LEGACY_S3_PRE_8("26.6", "23G71", 13, 26, 17),
    IOS_LEGACY_S3("26.6", "23G71", 17, 26, 17),
    // iOS 18.6 22G86: NRPairingCompatibilityVersionInfo (min=23, max=24);
    // identityservicesd 0x1002f0824 (capabilityFlags=0x2ff, serviceMinCompatibilityVersion=20).
    IOS_18_6("18.6", "22G86", 23, 24, 20),
    // iOS 26.2 23C54: NR systemVersions init 0x1afb0..0x1b004 (min=24, max=25);
    // IDS didConnectControlChannel 0x1002cc130..0x1002cc21c (control="5", cap=0x3ff, serviceMin=31).
    IOS_26_2("26.2", "23C54", 24, 25, 31),
    IOS_26_6("26.6", "23G71", 25, 26, 32),
    // iOS 27.0.1 24A446: NR systemVersions init 0x23d2de2a4;
    // IDS didConnectControlChannel 0x1006fef34 (control=5, service minimum NSNumber=40).
    IOS_27_0_1("27.0.1", "24A446", 26, 27, 40);

    final String version, build;
    final int minimum, maximum, serviceMinimum;
    // NanoRegistry hardware identity shared with IDS and other companion services.
    final String model, hwModel, marketingName;
    final long chipId;

    CompanionProtocolProfile(String version, String build, int minimum, int maximum, int serviceMinimum) {
        this.version = version; this.build = build; this.minimum = minimum;
        this.maximum = maximum; this.serviceMinimum = serviceMinimum;
        this.model = IosCompanionProfile26_6.MODEL;
        this.hwModel = IosCompanionProfile26_6.HW_MODEL_STRING;
        this.marketingName = IosCompanionProfile26_6.MARKETING_PRODUCT_NAME;
        this.chipId = IosCompanionProfile26_6.CHIP_ID;
    }
    static CompanionProtocolProfile forPeerMaximum(int maximum) {
        if (maximum >= 13 && maximum <= 16) return IOS_LEGACY_S3_PRE_8;
        if (maximum >= 17 && maximum <= 22) return IOS_LEGACY_S3;
        if (maximum == 23) return IOS_18_6;
        if (maximum == 24) return IOS_26_2;
        if (maximum == 25) return IOS_26_6;
        if (maximum == 26 || maximum == 27) return IOS_27_0_1;
        throw new IllegalArgumentException("No verified companion protocol profile for the observed Watch version");
    }
    boolean accepts(int peer) { return peer >= minimum && peer <= maximum; }
    boolean acceptsRange(long peerMin, long peerMax) {
        return peerMin > 0
                && peerMax >= peerMin
                && Math.max(minimum, peerMin) <= Math.min(maximum, peerMax);
    }
    static CompanionProtocolProfile forPeerRangeOrNull(long peerMin, long peerMax) {
        if (peerMin <= 0 || peerMax < peerMin) {
            return null;
        }
        if (peerMax >= 13 && peerMax <= 27) {
            CompanionProtocolProfile preferred = forPeerMaximum((int) peerMax);
            if (preferred.acceptsRange(peerMin, peerMax)) {
                return preferred;
            }
        }
        CompanionProtocolProfile[] all = values();
        for (int i = all.length - 1; i >= 0; i--) {
            if (all[i].acceptsRange(peerMin, peerMax)) {
                return all[i];
            }
        }
        return null;
    }
    /** watchOS 6-10 / Strategy 3 peers (max 13..22) may alias bulletin session acknowledgements. */
    boolean usesCompatibility21Bulletins() { return this == IOS_LEGACY_S3 || this == IOS_LEGACY_S3_PRE_8; }
    boolean supportsDirectMsgInfo() { return this != IOS_LEGACY_S3_PRE_8; }
    IdsControlChannelCodec.HelloMessage hello(UUID instance, UUID device, boolean direct) {
        var legacy = IosCompanionProfile26_6.hello(instance, device, false, direct && supportsDirectMsgInfo(), true);
        try {
            long capabilityFlags = this == IOS_18_6
                    ? (0x2ffL | (direct ? IosCompanionProfile26_6.CAPABILITY_DIRECT_MESSAGING : 0L))
                    : legacy.capabilityFlags;
            return new IdsControlChannelCodec.HelloMessage(legacy.controlChannelVersion, legacy.productName,
                    version, build, model, maximum, minimum, maximum, instance, device,
                    capabilityFlags, serviceMinimum);
        } finally { legacy.destroy(); }
    }
    NormalLinkLocalDeviceProfile normalLink(String identifier) {
        return new NormalLinkLocalDeviceProfile(IosCompanionProfile26_6.DEVICE_NAME, build,
                IosCompanionProfile26_6.wireIdsDeviceIdentifier(identifier), ApplePairingNotifyPayloads.COMPANION_DEVICE_TYPE, true, true);
    }
    java.util.Map<String, String> idsPrivateDeviceData(String identifier) {
        var data = new java.util.LinkedHashMap<>(IosCompanionProfile26_6.idsPrivateDeviceData(identifier));
        data.put("pv", version); data.put("pb", build);
        return java.util.Collections.unmodifiableMap(data);
    }
    String[] capabilities() {
        if (this == IOS_18_6 || this == IOS_26_2 || this == IOS_26_6
                || this == IOS_LEGACY_S3 || this == IOS_LEGACY_S3_PRE_8) {
            return PhoneCapabilityUuids26_6.VALUES.clone();
        }
        var values = new java.util.LinkedHashSet<>(java.util.List.of(PhoneCapabilityUuids26_6.VALUES));
        // Removed from 24A446 NRLocalPropertyMonitor getter; three new unconditional entries.
        values.remove("282f1ee6-a144-4106-affb-2bdb5b59fd0d");
        values.remove("b4c9f855-8bbe-5bd6-81ce-0a24d8e4aa74");
        values.add("6f13ff03-6511-4180-bbf3-4c231c10d458");
        values.add("3b512c1e-f8d5-4fe7-b109-1ad8ef7f924d");
        values.add("a781cb9f-7992-4ee7-a6ba-723b6fb0b65e");
        // Do not invent the new AllDayHeartRate/AudioIntelligence feature-gate results.
        return values.toArray(String[]::new);
    }
}
