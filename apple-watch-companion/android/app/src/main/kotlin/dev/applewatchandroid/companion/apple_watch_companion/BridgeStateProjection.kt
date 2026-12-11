package dev.applewatchandroid.companion.apple_watch_companion

import android.os.Build
import android.os.Bundle

/** Bundle projection retains native presence and observation timestamps. */
internal object BridgeStateProjection {
    internal fun getBundleList(data: Bundle, key: String): ArrayList<Bundle>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            data.getParcelableArrayList(key, Bundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableArrayList(key)
        }

    fun from(data: Bundle): Map<String, Any> = buildMap {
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
        for (key in listOf("notificationAccessGranted", "notificationListenerConnected",
                "notificationRelayEnabled", "notificationRelayReady", "nowPlayingEnabled", "notificationImages", "weatherMapsCompass", "notificationOnlyWhenScreenOff")) {
            if (data.containsKey(key)) put(key, data.getBoolean(key))
        }
        if (data.containsKey("notificationPendingCount")) put("notificationPendingCount", data.getInt("notificationPendingCount"))
        val notificationApps = getBundleList(data, "notificationApps")
        if (notificationApps != null && notificationApps.size <= 1024) {
            put("notificationApps", notificationApps.map { row -> mapOf(
                "packageName" to row.getString("packageName"), "name" to row.getString("name"),
                "enabled" to row.getBoolean("enabled"), "observed" to row.getBoolean("observed", true)) })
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
        val candidates = getBundleList(data, "discoveredWatches") ?: arrayListOf()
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
        putAll(NativeFaceIpcProjection.from(data))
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

}
