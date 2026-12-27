package dev.applewatchandroid.companion.apple_watch_companion

import android.os.Build
import android.os.Bundle
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

internal interface KeyValueSource {
    fun containsKey(key: String): Boolean
    fun getBoolean(key: String, defaultValue: Boolean = false): Boolean
    fun getInt(key: String): Int
    fun getLong(key: String): Long
    fun getDouble(key: String): Double
    fun getString(key: String): String?
    fun getScalar(key: String): Any?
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
    @Suppress("DEPRECATION")
    override fun getScalar(key: String): Any? = BridgeStateProjection.sanitizeScalar(bundle.get(key))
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
    internal const val MAX_WATCH_SETTINGS = 128
    internal const val MAX_DEVICE_PROPERTY_CHARS = 64
    internal const val MAX_SYSDIAGNOSE_ARCHIVES = 64
    internal const val MAX_SYSDIAGNOSE_FILENAME_CHARS = 200
    internal const val MAX_SOFTWARE_UPDATE_TERMS_BYTES = 262_144
    internal const val MAX_WATCH_APPS_BYTES = 256 * 1024
    internal const val MAX_WATCH_STORAGE_BYTES = 256 * 1024
    internal const val MAX_WATCH_APP_PREFS_BYTES = 256 * 1024
    internal const val MAX_WATCH_APP_INSTALL_BYTES = 16 * 1024
    internal const val MAX_WATCH_PROFILES_BYTES = 128 * 1024
    internal const val MAX_WATCH_CONNECTIVITY_BYTES = 64 * 1024
    internal const val MAX_APPLE_ACCOUNT_BYTES = 8 * 1024
    internal const val MAX_WATCH_ACCOUNTS_BYTES = 16 * 1024
    internal const val MAX_WATCH_ACCOUNT_SYNC_BYTES = 8 * 1024
    internal const val MAX_WATCH_WALLET_BYTES = 128 * 1024
    internal const val MAX_WATCH_READINESS_BYTES = 16 * 1024
    private const val MAX_BUNDLE_ID_CHARS = 255
    private const val MAX_DETAIL_CHARS = 512
    private const val MAX_SAFE_JSON_INT = 9_007_199_254_740_992L
    private const val MAX_EPOCH_MS = 8_640_000_000_000_000L
    private val WATCH_SETTING_NAME_PATTERN = Regex("^[A-Z][A-Z0-9_]{1,63}$")
    private val VALID_WATCH_SETTING_VALUE_TYPES = setOf("BOOLEAN", "INTEGER", "FLOAT", "DOUBLE", "STRING")
    private val VALID_WATCH_SETTING_ORIGINS = setOf("phone", "watch")
    private val VALID_WATCH_APP_INSTALL_STATES = setOf(
        "OPENING_CHANNEL",
        "STAGE1_PLACEHOLDER",
        "STAGE2_TRANSFERRING",
        "STAGE2_INSTALLING",
        "CANCELLING",
        "COMPLETED",
        "FAILED",
        "CANCELLED",
    )
    private val VALID_APPLE_ACCOUNT_PHASES = setOf(
        "IDLE",
        "SIGNING_IN",
        "AWAITING_TWO_FACTOR",
        "VERIFYING_TWO_FACTOR",
        "SIGNED_IN",
        "ERROR",
    )
    private val VALID_WATCH_ACCOUNT_SYNC_STATES = setOf(
        "IDLE",
        "SYNCING",
        "SYNCED",
        "FAILED",
        "PROMPT_PENDING",
    )
    private val VALID_WATCH_WALLET_SYNC_PHASES = setOf(
        "IDLE",
        "RECONCILING",
        "PUSHING",
        "REMOVING",
        "SYNCED",
        "ERROR",
    )

    private fun sanitizeBoundedAscii(raw: String?, maxLen: Int): String? {
        if (raw == null) return null
        if (!raw.all { it in '\u0020'..'\u007E' }) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > maxLen) return null
        return trimmed
    }

    internal fun isSafeSysdiagnoseFilename(raw: String?): Boolean {
        if (raw == null || raw.isEmpty() || raw.length > MAX_SYSDIAGNOSE_FILENAME_CHARS) return false
        if (raw == "." || raw.contains("..") || raw.contains('/') || raw.contains('\\')) return false
        return raw.all { it in '\u0021'..'\u007E' }
    }

    internal fun decodeStrictUtf8(bytes: ByteArray, maxBytes: Int): String? {
        if (bytes.isEmpty() || bytes.size > maxBytes) return null
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** Returns a `StandardMessageCodec`-safe scalar (`Boolean`, `Int`, `Long`, finite `Double`, `String`) or `null`. */
    internal fun sanitizeScalar(raw: Any?): Any? = when (raw) {
        is Boolean -> raw
        is Byte -> raw.toInt()
        is Short -> raw.toInt()
        is Int -> raw
        is Long -> raw
        is Float -> {
            val d = raw.toDouble()
            if (d.isFinite()) (if (d == 0.0) 0.0 else d) else null
        }
        is Double -> if (raw.isFinite()) (if (raw == 0.0) 0.0 else raw) else null
        is String -> raw
        else -> null
    }

    internal fun projectWatchSettings(source: KeyValueSource): Map<String, Map<String, Any?>> = buildMap {
        for (settingName in source.keySet()) {
            if (size >= MAX_WATCH_SETTINGS) break
            if (!WATCH_SETTING_NAME_PATTERN.matches(settingName)) continue
            val entry = source.getSource(settingName) ?: continue
            val projected = buildMap<String, Any?> {
                if (entry.containsKey("value")) {
                    entry.getScalar("value")?.let { put("value", it) }
                }
                entry.getString("valueType")?.takeIf { it in VALID_WATCH_SETTING_VALUE_TYPES }?.let {
                    put("valueType", it)
                }
                entry.getString("origin")?.takeIf { it in VALID_WATCH_SETTING_ORIGINS }?.let {
                    put("origin", it)
                }
                if (entry.containsKey("observedAtMs")) {
                    val observedAtMs = entry.getLong("observedAtMs")
                    if (observedAtMs in 1L..MAX_EPOCH_MS) {
                        put("observedAtMs", observedAtMs)
                    }
                }
                if (entry.containsKey("sourceTimestamp")) {
                    val sourceTs = entry.getDouble("sourceTimestamp")
                    if (sourceTs.isFinite() && sourceTs > 0.0) {
                        put("sourceTimestamp", sourceTs)
                    }
                }
                if (entry.containsKey("phoneWriteMs")) {
                    val phoneWriteMs = entry.getLong("phoneWriteMs")
                    if (phoneWriteMs in 1L..MAX_EPOCH_MS) {
                        put("phoneWriteMs", phoneWriteMs)
                    }
                }
            }
            if (projected.isNotEmpty()) {
                put(settingName, projected)
            }
        }
    }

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
            "health" to true, "appManagement" to true, "appStorage" to true, "appLayout" to true,
            "appInstaller" to true, "watchConnectivity" to true, "appleAccount" to true,
            "watchWallet" to true,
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
        for (key in listOf("serialNumber", "bluetoothAddress", "wifiAddress", "wifiSavedSecurity")) {
            sanitizeBoundedAscii(data.getString(key), MAX_DEVICE_PROPERTY_CHARS)?.let { put(key, it) }
        }
        if (data.containsKey("wifiSavedHidden")) {
            put("wifiSavedHidden", data.getBoolean("wifiSavedHidden"))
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
        data.getSource("watchSettings")?.let { watchSettings ->
            put("watchSettings", projectWatchSettings(watchSettings))
        }
        var flatWatchSettingCount = 0
        for (key in data.keySet()) {
            if (!key.startsWith("watchSetting_") || key.endsWith("_observedAt")) continue
            if (flatWatchSettingCount >= MAX_WATCH_SETTINGS) break
            val settingName = key.removePrefix("watchSetting_")
            if (!WATCH_SETTING_NAME_PATTERN.matches(settingName)) continue
            val scalar = data.getScalar(key) ?: continue
            put(key, scalar)
            flatWatchSettingCount++
            val obsKey = "${key}_observedAt"
            if (data.containsKey(obsKey)) {
                val ts = data.getLong(obsKey)
                if (ts in 1L..MAX_EPOCH_MS) {
                    put(obsKey, ts)
                }
            }
        }
        for (key in listOf("batteryObservedAt", "aboutObservedAt", "availableStorageBytes",
                "numberOfApps", "numberOfSongs", "numberOfPhotos", "purgeableSpaceBytes", "userDeletableSpaceBytes")) {
            if (data.containsKey(key)) put(key, data.getLong(key))
        }
        putEpochMs(data, "sysdiagnoseObservedAt")
        putAll(projectWatchAppEcosystemMetadata(data))
        putNonNegativeInt(data, "sysdiagnoseEntryCount")
        data.getStringArrayList("sysdiagnoseArchives")?.let { rawArchives ->
            val safe = ArrayList<String>(minOf(rawArchives.size, MAX_SYSDIAGNOSE_ARCHIVES))
            for (entry in rawArchives) {
                if (safe.size >= MAX_SYSDIAGNOSE_ARCHIVES) break
                if (isSafeSysdiagnoseFilename(entry) && entry !in safe) {
                    safe.add(entry)
                }
            }
            put("sysdiagnoseArchives", safe)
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
            data.getByteArray("termsUtf8")?.let { terms ->
                if (terms.isNotEmpty() && terms.size <= MAX_SOFTWARE_UPDATE_TERMS_BYTES) {
                    put("termsUtf8", terms)
                }
            }
            putAll(projectDomainJsonResponse(data, "watchApps", MAX_WATCH_APPS_BYTES, boundedRevision = false))
            putAll(projectDomainJsonResponse(data, "watchStorage", MAX_WATCH_STORAGE_BYTES))
            putAll(projectDomainJsonResponse(data, "watchAppPrefs", MAX_WATCH_APP_PREFS_BYTES))
            putAll(projectDomainJsonResponse(data, "watchAppInstall", MAX_WATCH_APP_INSTALL_BYTES))
            putAll(projectDomainJsonResponse(data, "watchProfiles", MAX_WATCH_PROFILES_BYTES))
            putAll(projectDomainJsonResponse(data, "watchConnectivity", MAX_WATCH_CONNECTIVITY_BYTES))
            putAll(projectDomainJsonResponse(data, "appleAccount", MAX_APPLE_ACCOUNT_BYTES))
            if (data.containsKey("appleAccountUpdatedAt")) {
                val updatedAt = data.getLong("appleAccountUpdatedAt")
                if (updatedAt in 0L..MAX_EPOCH_MS) {
                    put("appleAccountUpdatedAt", updatedAt)
                }
            }
            putAll(projectDomainJsonResponse(data, "watchAccounts", MAX_WATCH_ACCOUNTS_BYTES))
            putAll(projectDomainJsonResponse(data, "watchAccountSync", MAX_WATCH_ACCOUNT_SYNC_BYTES))
            putAll(projectDomainJsonResponse(data, "watchWallet", MAX_WATCH_WALLET_BYTES))
            putAll(projectDomainJsonResponse(data, "watchReadiness", MAX_WATCH_READINESS_BYTES))
            for (key in listOf(
                "featureStatus",
                "receivingNumber",
                "setting",
                "packageName",
                "bundleId",
                "displayName",
                "shortVersion",
                "profileUdidStatus",
                "bindingId",
                "watchAppBundleId",
            )) {
                data.getString(key)?.takeIf { it.length <= MAX_BUNDLE_ID_CHARS }?.let { put(key, it) }
            }
            data.getString("detail")?.takeIf { it.length <= MAX_DETAIL_CHARS }?.let { put("detail", it) }
            if (data.containsKey("errorCode")) {
                when (val code = data.getScalar("errorCode")) {
                    is String -> sanitizeBoundedAscii(code, MAX_DEVICE_PROPERTY_CHARS)?.let { put("errorCode", it) }
                    is Int, is Long -> put("errorCode", code)
                    else -> Unit
                }
            }
            if (data.containsKey("value")) {
                data.getScalar("value")?.let { put("value", it) }
            }
            for (key in listOf(
                "accepted",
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
            for (key in listOf("byteOffset", "totalBytes")) {
                if (data.containsKey(key)) {
                    val value = data.getLong(key)
                    if (value in 0L..MAX_SAFE_JSON_INT) {
                        put(key, value)
                    }
                }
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

    private fun MutableMap<String, Any>.putEpochMs(source: KeyValueSource, key: String) {
        if (source.containsKey(key)) {
            val observedAt = source.getLong(key)
            if (observedAt in 0L..MAX_EPOCH_MS) {
                put(key, observedAt)
            }
        }
    }

    private fun MutableMap<String, Any>.putSafeLong(source: KeyValueSource, key: String) {
        if (source.containsKey(key)) {
            val value = source.getLong(key)
            if (value in 0L..MAX_SAFE_JSON_INT) {
                put(key, value)
            }
        }
    }

    private fun MutableMap<String, Any>.putNonNegativeLong(source: KeyValueSource, key: String) {
        if (source.containsKey(key)) {
            val value = source.getLong(key)
            if (value >= 0L) {
                put(key, value)
            }
        }
    }

    private fun MutableMap<String, Any>.putNonNegativeInt(source: KeyValueSource, key: String) {
        if (source.containsKey(key)) {
            val count = source.getInt(key)
            if (count >= 0) {
                put(key, count)
            }
        }
    }

    private fun MutableMap<String, Any>.putBooleanIfPresent(source: KeyValueSource, key: String) {
        if (source.containsKey(key)) {
            put(key, source.getBoolean(key))
        }
    }

    private fun MutableMap<String, Any>.putBoundedAscii(
        source: KeyValueSource,
        key: String,
        maxLen: Int = MAX_DEVICE_PROPERTY_CHARS,
    ) {
        sanitizeBoundedAscii(source.getString(key), maxLen)?.let { put(key, it) }
    }

    private fun projectDomainJsonResponse(
        source: KeyValueSource,
        prefix: String,
        maxBytes: Int,
        boundedRevision: Boolean = true,
    ): Map<String, Any> = buildMap {
        source.getByteArray("${prefix}Utf8")?.let { raw ->
            decodeStrictUtf8(raw, maxBytes)?.let { decoded ->
                put("${prefix}Json", decoded)
            }
        }
        putBooleanIfPresent(source, "${prefix}Live")
        if (boundedRevision) {
            putSafeLong(source, "${prefix}Revision")
        } else {
            putNonNegativeLong(source, "${prefix}Revision")
        }
        putEpochMs(source, "${prefix}ObservedAt")
    }

    private fun projectWatchAppEcosystemMetadata(source: KeyValueSource): Map<String, Any> = buildMap {
        // M1 Watch Apps (revision is non-negative Long without MAX_SAFE_JSON_INT ceiling).
        putEpochMs(source, "watchAppsObservedAt")
        putNonNegativeLong(source, "watchAppsRevision")
        putNonNegativeInt(source, "watchAppsCount")
        putNonNegativeInt(source, "watchAppsAvailableSystemCount")
        putBooleanIfPresent(source, "watchAppsRemovabilityObserved")
        putBooleanIfPresent(source, "watchAppsComplete")
        putBoundedAscii(source, "watchAppsPair")
        putBoundedAscii(source, "watchAppsEpoch")

        // M2 Watch Storage.
        putEpochMs(source, "watchStorageObservedAt")
        for (key in listOf(
            "watchStorageRevision",
            "watchStorageCapacityBytes",
            "watchStorageUsedBytes",
            "watchStorageAvailableBytes",
        )) {
            putSafeLong(source, key)
        }
        putNonNegativeInt(source, "watchStorageAppCount")
        putBoundedAscii(source, "watchStoragePair")
        putBoundedAscii(source, "watchStorageEpoch")

        // M3 Watch App Preferences.
        putEpochMs(source, "watchAppPrefsObservedAt")
        putSafeLong(source, "watchAppPrefsRevision")
        putNonNegativeInt(source, "watchAppPrefsIconCount")
        putNonNegativeInt(source, "watchAppPrefsFavoritesCount")
        putBooleanIfPresent(source, "watchAppPrefsAppStoreReady")
        putBoundedAscii(source, "watchAppPrefsPair")
        putBoundedAscii(source, "watchAppPrefsEpoch")

        // M4 Watch App Install.
        putEpochMs(source, "watchAppInstallObservedAt")
        putSafeLong(source, "watchAppInstallRevision")
        if (source.containsKey("watchAppInstallProgress")) {
            val progress = source.getDouble("watchAppInstallProgress")
            if (progress.isFinite() && progress in 0.0..1.0) {
                put("watchAppInstallProgress", if (progress == 0.0) 0.0 else progress)
            }
        }
        sanitizeBoundedAscii(source.getString("watchAppInstallState"), 32)
            ?.takeIf { it in VALID_WATCH_APP_INSTALL_STATES }
            ?.let { put("watchAppInstallState", it) }
        putBoundedAscii(source, "watchAppInstallBundleId", MAX_BUNDLE_ID_CHARS)
        putBoundedAscii(source, "watchAppInstallPair")
        putBoundedAscii(source, "watchAppInstallEpoch")
        putBoundedAscii(source, "watchAppInstallInstallId")

        // M4 Provisioning Profiles.
        putEpochMs(source, "watchProfilesObservedAt")
        putSafeLong(source, "watchProfilesRevision")
        putNonNegativeInt(source, "watchProfilesCount")
        putBoundedAscii(source, "watchProfilesPair")
        putBoundedAscii(source, "watchProfilesEpoch")

        // M5 WatchConnectivity.
        putEpochMs(source, "watchConnectivityObservedAt")
        putSafeLong(source, "watchConnectivityRevision")
        putBooleanIfPresent(source, "watchConnectivityDaemonReady")
        for (key in listOf(
            "watchConnectivityReachableCount",
            "watchConnectivityBindingCount",
            "watchConnectivityPendingApprovalCount",
        )) {
            putNonNegativeInt(source, key)
        }
        putBoundedAscii(source, "watchConnectivityPair")
        putBoundedAscii(source, "watchConnectivityEpoch")

        // Phase A4 Apple Account & Watch Accounts / Sync metadata.
        putSafeLong(source, "appleAccountRevision")
        putEpochMs(source, "appleAccountUpdatedAt")
        sanitizeBoundedAscii(source.getString("appleAccountPhase"), 32)
            ?.takeIf { it in VALID_APPLE_ACCOUNT_PHASES }
            ?.let { put("appleAccountPhase", it) }
        putBooleanIfPresent(source, "appleAccountSignedIn")
        putBooleanIfPresent(source, "appleAccountHasPendingPrompt")

        putSafeLong(source, "watchAccountsRevision")
        putEpochMs(source, "watchAccountsObservedAt")
        putBoundedAscii(source, "watchAccountsPair")
        putBoundedAscii(source, "watchAccountsEpoch")

        putSafeLong(source, "watchAccountSyncRevision")
        putEpochMs(source, "watchAccountSyncObservedAt")
        sanitizeBoundedAscii(source.getString("watchAccountSyncState"), 32)
            ?.takeIf { it in VALID_WATCH_ACCOUNT_SYNC_STATES }
            ?.let { put("watchAccountSyncState", it) }
        putBoundedAscii(source, "watchAccountSyncPair")
        putBoundedAscii(source, "watchAccountSyncEpoch")

        // Phase A5 Wallet & Autonomous Apple Pay / App Store Readiness metadata.
        putSafeLong(source, "watchWalletSeq")
        putBoundedAscii(source, "watchWalletPair")
        putBoundedAscii(source, "watchWalletEpoch")
        putSafeLong(source, "watchWalletRevision")
        putEpochMs(source, "watchWalletObservedAt")
        sanitizeBoundedAscii(source.getString("watchWalletSyncPhase"), 32)
            ?.takeIf { it in VALID_WATCH_WALLET_SYNC_PHASES }
            ?.let { put("watchWalletSyncPhase", it) }
        putBooleanIfPresent(source, "watchWalletReconciled")
        putNonNegativeInt(source, "watchWalletPassCount")

        putSafeLong(source, "watchReadinessSeq")
        putBoundedAscii(source, "watchReadinessPair")
        putBoundedAscii(source, "watchReadinessEpoch")
        putSafeLong(source, "watchReadinessRevision")
        putEpochMs(source, "watchReadinessObservedAt")
        putBooleanIfPresent(source, "watchReadinessPasscodeKnown")
        putBooleanIfPresent(source, "watchReadinessHasPasscodeSet")
        putBooleanIfPresent(source, "watchReadinessProxyAck")
        putEpochMs(source, "watchReadinessLastProbeAt")
    }
}
