package dev.applewatchandroid.companion.apple_watch_companion

import android.os.Build
import android.os.Bundle

internal interface KeyValueSource {
    fun containsKey(key: String): Boolean
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean
    fun getInt(key: String): Int
    fun getLong(key: String): Long
    fun getDouble(key: String): Double
    fun getString(key: String): String?
    fun getByteArray(key: String): ByteArray?
    fun getIntArray(key: String): IntArray?
    fun getStringArray(key: String): Array<String>?
    fun getStringArrayList(key: String): List<String>?
    fun getSource(key: String): KeyValueSource?
    fun getSourceList(key: String): List<KeyValueSource>?
    fun keySet(): Set<String>
}

internal class AndroidBundleSource(private val bundle: Bundle) : KeyValueSource {
    override fun containsKey(key: String): Boolean = bundle.containsKey(key)
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = bundle.getBoolean(key, defaultValue)
    override fun getInt(key: String): Int = bundle.getInt(key)
    override fun getLong(key: String): Long = bundle.getLong(key)
    override fun getDouble(key: String): Double = bundle.getDouble(key)
    override fun getString(key: String): String? = bundle.getString(key)
    override fun getByteArray(key: String): ByteArray? = bundle.getByteArray(key)
    override fun getIntArray(key: String): IntArray? = bundle.getIntArray(key)
    override fun getStringArray(key: String): Array<String>? = bundle.getStringArray(key)
    override fun getStringArrayList(key: String): List<String>? = bundle.getStringArrayList(key)
    override fun getSource(key: String): KeyValueSource? = bundle.getBundle(key)?.let(::AndroidBundleSource)
    override fun getSourceList(key: String): List<KeyValueSource>? =
        BridgeStateProjection.getBundleList(bundle, key)?.map(::AndroidBundleSource)
    override fun keySet(): Set<String> = bundle.keySet()
}

/** Bundle projection retains native presence and observation timestamps. */
internal object BridgeStateProjection {
    internal const val MAX_NOTIFICATION_APPS = 1024
    internal const val MAX_ICON_BATCH_PACKAGES = 32
    internal const val MAX_COMPANION_ICON_BYTES = 8 * 1024
    internal const val MAX_DIAGNOSTIC_ENTRIES = 200

    internal fun getBundleList(data: Bundle, key: String): ArrayList<Bundle>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableArrayList(key, Bundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableArrayList(key)
        }

    fun from(data: Bundle): Map<String, Any> =
        fromSource(AndroidBundleSource(data), NativeFaceIpcProjection.from(data))

    internal fun fromSource(
        data: KeyValueSource,
        nativeFaces: Map<String, Any> = emptyMap(),
    ): Map<String, Any> = buildMap {
        put("connected", data.getBoolean("connected", false))
        put("bridgeAvailable", true)
        put("features", mapOf(
            "nativeFaces" to true, "watchSettings" to true, "telemetry" to true,
            "phoneFind" to true, "notificationRelay" to true, "softwareUpdates" to true,
            "health" to true, "appManagement" to false,
            "phoneServices" to data.getBoolean("phoneServicesAvailable", false)))
        put("pairingAvailable", true)
        put("discoveryAvailable", false)
        put("wifiAvailable", true)
        for (key in listOf(
            "notificationAccessGranted",
            "notificationListenerConnected",
            "notificationRelayEnabled",
            "notificationRelayReady",
            "nowPlayingEnabled",
            "notificationImages",
            "weatherMapsCompass",
            "notificationOnlyWhenScreenOff",
            "notificationMirrorDnd",
            "watchNotificationIndicator",
            "watchShowSummaryWhenLocked",
            "watchTapToShowFullNotification",
            "watchCoverToMute",
            "lastLightsPlayed",
        )) {
            if (data.containsKey(key)) put(key, data.getBoolean(key))
        }
        for (key in listOf(
            "notificationPendingCount",
            "notificationScreenOnMode",
            "notificationBlockedCount",
            "notificationQuietCount",
        )) {
            if (data.containsKey(key)) put(key, data.getInt(key))
        }
        for (key in listOf("notificationCatalogRevision", "lastLightsObservedMs")) {
            if (data.containsKey(key)) put(key, data.getLong(key))
        }
        // Backward compatibility if connected to an older Bridge APK that still bundles notificationApps.
        val notificationApps = data.getSourceList("notificationApps")
        if (notificationApps != null && notificationApps.size <= MAX_NOTIFICATION_APPS) {
            put("notificationApps", projectNotificationApps(notificationApps))
        }
        data.getString("deviceName")?.let { put("deviceName", it) }
        for (key in listOf("pairId", "pairState", "productType", "buildVersion", "connectionStatus",
                "setupPhase", "discoveredProductType", "discoveredWatchOs", "activationTitle",
                "activationMessage", "bridgeJournal", "identityError", "softwareUpdateJson",
                "savedWifiSsid")) {
            data.getString(key)?.let { put(key, it) }
        }
        for (key in listOf("identityKnown", "hasPair", "operationalEligible", "activationConfirmed",
                "setupRunning", "pinRequired", "bluetoothPermission")) put(key, data.getBoolean(key, false))
        if (data.containsKey("pairingStrategy")) put("pairingStrategy", data.getInt("pairingStrategy"))
        if (data.containsKey("idsLinkKind")) put("idsLinkKind", data.getInt("idsLinkKind"))
        data.getIntArray("supportedStrategies")?.let { put("supportedStrategies", it.toList()) }
        if (data.containsKey("activationChallengeId")) put("activationChallengeId", data.getInt("activationChallengeId"))
        data.getStringArray("activationFields")?.let { put("activationFields", it.toList()) }
        val candidates = data.getSourceList("discoveredWatches") ?: emptyList()
        put("discoveredWatches", candidates.map { row -> buildMap<String, Any?> {
            put("token", row.getString("token"))
            put("productType", row.getString("productType"))
            row.getString("displayName")?.let { put("displayName", it) }
            put("watchOs", row.getString("watchOs"))
            put("rssi", row.getInt("rssi"))
            if (row.containsKey("strategy")) put("strategy", row.getInt("strategy"))
            if (row.containsKey("experimental")) put("experimental", row.getBoolean("experimental"))
        } })
        put("observedAt", data.getLong("observedAt"))
        if (data.containsKey("batteryLevel")) {
            put("batteryLevel", data.getInt("batteryLevel"))
        }
        if (data.containsKey("isCharging")) put("isCharging", data.getBoolean("isCharging"))
        put("chargingObserved", data.getBoolean("chargingObserved", false))
        for (key in listOf("phoneFindAvailable", "phoneFlashPermission", "phoneFindKnown",
                "phoneFindActive", "phoneFindLocalProbe", "phoneFindDidPlay")) {
            if (data.containsKey(key)) put(key, data.getBoolean(key))
        }
        if (data.containsKey("phoneFindBehavior")) put("phoneFindBehavior", data.getInt("phoneFindBehavior"))
        if (data.containsKey("phoneFindObservedAt")) put("phoneFindObservedAt", data.getLong("phoneFindObservedAt"))
        data.getString("phoneFindStopReason")?.let { put("phoneFindStopReason", it) }
        for (setting in listOf("RIGHT_WRIST", "INVERT_SCREEN", "TIME_24_HOUR")) {
            val key = "watchSetting_$setting"
            if (data.containsKey(key) && data.containsKey("${key}_observedAt")) {
                put(key, data.getBoolean(key))
                put("${key}_observedAt", data.getLong("${key}_observedAt"))
            }
        }
        for (key in listOf("batteryObservedAt", "aboutObservedAt", "availableStorageBytes",
                "numberOfApps", "numberOfSongs", "numberOfPhotos", "purgeableSpaceBytes", "userDeletableSpaceBytes")) {
            if (data.containsKey(key)) put(key, data.getLong(key))
        }
        putAll(nativeFaces)
        for (key in listOf("monogramPreferencePair", "monogramPreferenceEpoch", "monogramPreferenceText")) {
            data.getString(key)?.let { put(key, it) }
        }
        if (data.containsKey("monogramPreferenceSourceTimestamp")) {
            put("monogramPreferenceSourceTimestamp", data.getDouble("monogramPreferenceSourceTimestamp"))
        }
        if (data.containsKey("monogramPreferenceObservedAt")) {
            put("monogramPreferenceObservedAt", data.getLong("monogramPreferenceObservedAt"))
        }
        for (key in listOf("pigmentMirrorPair", "pigmentMirrorEpoch", "pigmentMirrorOrigin", "pigmentMirrorRequestId")) {
            data.getString(key)?.let { put(key, it) }
        }
        if (data.containsKey("monogramMirrorVersion")) put("monogramMirrorVersion", data.getInt("monogramMirrorVersion"))
        if (data.containsKey("monogramMirrorKnown")) put("monogramMirrorKnown", data.getBoolean("monogramMirrorKnown"))
        for (key in listOf("monogramMirrorPair", "monogramMirrorEpoch", "monogramMirrorOrigin", "monogramMirrorRequestId", "monogramMirrorRevision", "monogramMirrorText")) {
            data.getString(key)?.let { put(key, it) }
        }
        if (data.containsKey("monogramMirrorSourceTimestamp")) put("monogramMirrorSourceTimestamp", data.getDouble("monogramMirrorSourceTimestamp"))
        if (data.containsKey("monogramMirrorUpdatedAt")) put("monogramMirrorUpdatedAt", data.getLong("monogramMirrorUpdatedAt"))
        if (data.containsKey("pigmentMirrorSourceTimestamp")) put("pigmentMirrorSourceTimestamp", data.getDouble("pigmentMirrorSourceTimestamp"))
        if (data.containsKey("pigmentMirrorUpdatedAt")) put("pigmentMirrorUpdatedAt", data.getLong("pigmentMirrorUpdatedAt"))
        data.getStringArrayList("pigmentMirrorNames")?.let {
            if (it.size <= 1023) put("pigmentMirrorNames", it.toList())
        }
        if (data.containsKey("pigmentMirrorVersion")) put("pigmentMirrorVersion", data.getInt("pigmentMirrorVersion"))
        for (key in listOf("pigmentMirrorAutomaticOrigin", "pigmentMirrorAutomaticRequestId")) {
            data.getString(key)?.let { put(key, it) }
        }
        if (data.containsKey("pigmentMirrorAutomaticTimestamp")) put("pigmentMirrorAutomaticTimestamp", data.getDouble("pigmentMirrorAutomaticTimestamp"))
        if (data.containsKey("pigmentMirrorAutomaticUpdatedAt")) put("pigmentMirrorAutomaticUpdatedAt", data.getLong("pigmentMirrorAutomaticUpdatedAt"))
        data.getStringArrayList("pigmentMirrorAutomaticNames")?.let {
            if (it.size <= 1023) put("pigmentMirrorAutomaticNames", it.toList())
        }
        for (key in listOf("pigmentPreferencePair", "pigmentPreferenceEpoch")) {
            data.getString(key)?.let { put(key, it) }
        }
        if (data.containsKey("pigmentPreferenceSourceTimestamp")) {
            put("pigmentPreferenceSourceTimestamp", data.getDouble("pigmentPreferenceSourceTimestamp"))
        }
        if (data.containsKey("pigmentPreferenceObservedAt")) {
            put("pigmentPreferenceObservedAt", data.getLong("pigmentPreferenceObservedAt"))
        }
        data.getStringArrayList("pigmentPreferenceNames")?.let {
            if (it.size <= 1023) put("pigmentPreferenceNames", it.toList())
        }
        for (key in listOf("healthConnectAvailable", "healthConnectEnabled", "healthConnectNeedsPermissions")) {
            if (data.containsKey(key)) put(key, data.getBoolean(key))
        }
        for (key in listOf("healthConnectGrantedCount", "healthConnectTotalCount")) {
            if (data.containsKey(key)) put(key, data.getInt(key))
        }
        data.getString("healthConnectStatus")?.let { put("healthConnectStatus", it) }
        data.getString("healthHistoryStatus")?.let { put("healthHistoryStatus", it) }
        if (data.containsKey("healthPresent")) put("healthPresent", data.getBoolean("healthPresent"))
        if (data.containsKey("healthObservedAt")) put("healthObservedAt", data.getLong("healthObservedAt"))
        if (data.containsKey("healthSyncCompletedAtMs")) put("healthSyncCompletedAtMs", data.getLong("healthSyncCompletedAtMs"))
        if (data.containsKey("liveHeartRateActive")) put("liveHeartRateActive", data.getBoolean("liveHeartRateActive"))
        if (data.containsKey("liveHeartRateBpm")) put("liveHeartRateBpm", data.getDouble("liveHeartRateBpm"))
        if (data.containsKey("liveHeartRateTimestampMs")) put("liveHeartRateTimestampMs", data.getLong("liveHeartRateTimestampMs"))
        if (data.containsKey("liveHeartRateReceivedAtMs")) put("liveHeartRateReceivedAtMs", data.getLong("liveHeartRateReceivedAtMs"))
        if (data.containsKey("liveHeartRateSpeculative")) put("liveHeartRateSpeculative", data.getBoolean("liveHeartRateSpeculative"))
        data.getString("watchWorkoutTriggerStatus")?.let { put("watchWorkoutTriggerStatus", it) }
        data.getString("healthDashboardJson")?.let {
            if (it.length <= 131_072) put("healthDashboardJson", it)
        }
        if (data.containsKey("sleepPresent")) put("sleepPresent", data.getBoolean("sleepPresent"))
        if (data.containsKey("sleepInBedPresent")) put("sleepInBedPresent", data.getBoolean("sleepInBedPresent"))
        for (key in listOf("sleepObservedAt", "sleepSessionStartMs", "sleepSessionEndMs")) {
            if (data.containsKey(key)) put(key, data.getLong(key))
        }
        for (key in listOf("sleepAsleepMinutes", "sleepAwakeMinutes", "sleepCoreMinutes",
                "sleepDeepMinutes", "sleepRemMinutes", "sleepUnspecifiedMinutes", "sleepInBedMinutes",
                "sleepWindowMinutes", "sleepMaskedUnionMinutes", "sleepWindowUncoveredMinutes",
                "sleepStageOverlapMinutes", "sleepDayBoundaryHour")) {
            if (data.containsKey(key)) put(key, data.getInt(key))
        }
        for (key in listOf("sleepWakeDate", "sleepBoundaryStartDate")) {
            data.getString(key)?.let { put(key, it) }
        }
    }

    internal fun projectNotificationApps(rows: List<KeyValueSource>): List<Map<String, Any?>> =
        rows.take(MAX_NOTIFICATION_APPS).map { row ->
            buildMap {
                put("packageName", row.getString("packageName"))
                val name = row.getString("name") ?: row.getString("label")
                put("name", name)
                row.getString("label")?.let { put("label", it) }
                put("enabled", row.getBoolean("enabled"))
                put("observed", row.getBoolean("observed", true))
                if (row.containsKey("alertLevel")) put("alertLevel", row.getInt("alertLevel"))
                if (row.containsKey("grouping")) put("grouping", row.getInt("grouping"))
                if (row.containsKey("soundEnabled")) put("soundEnabled", row.getBoolean("soundEnabled", true))
            }
        }

    internal fun projectNotificationIcons(icons: KeyValueSource): Map<String, ByteArray> = buildMap {
        for (pkg in icons.keySet()) {
            if (size >= MAX_ICON_BATCH_PACKAGES) break
            val bytes = icons.getByteArray(pkg) ?: continue
            if (bytes.isNotEmpty() && bytes.size <= MAX_COMPANION_ICON_BYTES) {
                put(pkg, bytes)
            }
        }
    }

    internal fun projectNotificationDiagnostics(rows: List<KeyValueSource>): List<Map<String, Any?>> =
        rows.take(MAX_DIAGNOSTIC_ENTRIES).map { row ->
            mapOf(
                "timestampMs" to row.getLong("timestampMs"),
                "sectionId" to row.getString("sectionId"),
                "kind" to row.getString("kind"),
                "detailCode" to row.getString("detailCode"),
            )
        }

    fun fromResponse(id: String, status: String, data: Bundle): Map<String, Any?> =
        fromResponseSource(id, status, AndroidBundleSource(data))

    internal fun fromResponseSource(id: String, status: String, data: KeyValueSource): Map<String, Any?> =
        buildMap {
            put("requestId", id)
            put("status", status)
            put("faceId", data.getString("faceId"))
            put("archive", data.getByteArray("archive"))
            put("uploadId", data.getString("uploadId"))
            put("sha256", data.getString("sha256"))
            for (key in listOf("featureStatus", "receivingNumber", "setting", "packageName")) {
                data.getString(key)?.let { put(key, it) }
            }
            for (key in listOf(
                "callsEnabled",
                "callsAvailable",
                "callPhoneGranted",
                "contactsEnabled",
                "callHistoryEnabled",
                "smsEnabled",
                "smsSendEnabled",
                "smsSendPermission",
                "capped",
                "stored",
                "watchQueued",
                "enabled",
                "soundEnabled",
                "lastLightsPlayed",
            )) {
                if (data.containsKey(key)) put(key, data.getBoolean(key))
            }
            for (key in listOf(
                "total",
                "offset",
                "blockedCount",
                "quietCount",
                "requestedCount",
                "returnedCount",
                "updatedCount",
                "alertLevel",
                "grouping",
            )) {
                if (data.containsKey(key)) put(key, data.getInt(key))
            }
            for (key in listOf("catalogRevision", "lastLightsObservedMs")) {
                if (data.containsKey(key)) put(key, data.getLong(key))
            }
            data.getSourceList("apps")?.let { rows ->
                if (rows.size <= MAX_NOTIFICATION_APPS) {
                    put("apps", projectNotificationApps(rows))
                }
            }
            data.getSource("icons")?.let { icons ->
                put("icons", projectNotificationIcons(icons))
            }
            data.getSourceList("entries")?.let { entries ->
                if (entries.size <= MAX_DIAGNOSTIC_ENTRIES) {
                    put("entries", projectNotificationDiagnostics(entries))
                }
            }
        }
}
