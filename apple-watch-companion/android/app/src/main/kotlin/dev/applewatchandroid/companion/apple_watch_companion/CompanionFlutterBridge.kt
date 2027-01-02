package dev.applewatchandroid.companion.apple_watch_companion

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

internal object CompanionBridgeContract {
    val allowedBridgeMethods: Set<String> = setOf(
        "pingWatch", "setActiveFace", "duplicateNativeFace", "removeNativeFace",
        "reorderNativeFaces", "updateNativeFace", "addNativeFace", "exportNativeFace",
        "beginNativeFaceImport", "appendNativeFaceImport", "finishNativeFaceImport", "cancelNativeFaceImport", "sendNotification",
        "refreshWatchState", "refreshFaceCollection", "pullHealth", "backfillHealthHistory", "setHealthConnectExport", "retryHealthConnectExport", "startLiveHeartRate", "stopLiveHeartRate", "triggerHeartRateMeasurement", "stopPhonePing",
        "setNotificationRelay", "listNotificationApps", "getNotificationAppIcons", "notificationDiagnostics", "retryPendingNotifications",
        "setWatchSetting", "setWeatherCities", "setNativePigmentVisibility", "setNativeMonogram", "syncWifi", "saveWifiCredentials",
        "getCallsStatus", "setCallsEnabled", "getContactsStatus", "setContactsEnabled", "syncContacts",
        "getCalendarStatus", "setCalendarEnabled", "syncCalendar",
        "getCallHistoryStatus", "setCallHistoryEnabled", "syncCallHistory",
        "getSmsStatus", "setSmsSyncEnabled", "setSmsSendEnabled", "setSmsReceivingNumber", "syncSms",
        "getClockSync", "setClockSync", "refreshClockSync", "clockTimerAction", "clockAlarmAction",
        "querySoftwareUpdate", "checkSoftwareUpdate", "resetSoftwareUpdateCheckpoint", "acceptSoftwareUpdateTerms", "readSoftwareUpdateTerms", "downloadSoftwareUpdate", "installSoftwareUpdate",
        "getWatchApps", "refreshWatchApps", "uninstallWatchApp", "installSystemWatchApp",
        "getWatchStorage", "refreshWatchStorage", "purgeWatchStorageCache",
        "getWatchAppPreferences", "updateWatchAppPreferences",
        "beginWatchAppUpload", "appendWatchAppUpload", "finishWatchAppUpload", "cancelWatchAppUpload",
        "cancelWatchAppInstall", "getWatchAppInstallState",
        "getWatchProfiles", "refreshWatchProfiles", "installWatchProfile", "removeWatchProfile",
        "getWatchConnectivityState", "approveWatchConnectivityPlugin", "revokeWatchConnectivityPlugin",
        "getAppleAccountState", "getWatchAccounts", "getWatchAccountSync",
        "refreshWatchAccounts", "refreshWatchAnisette",
        "appleAccountBeginSignIn", "appleAccountTriggerTwoFactor", "appleAccountSubmitTwoFactorCode",
        "appleAccountRequestSmsCode", "appleAccountSubmitSmsCode",
        "appleAccountCancelSignIn", "appleAccountSignOut",
        "syncWatchAppleAccount", "deleteWatchAppleAccount",
        "respondWatchAccountPrompt", "cancelWatchAccountPrompt",
        "getWatchWalletState", "refreshWatchWallet",
        "beginWatchWalletPassUpload", "appendWatchWalletPassUpload",
        "finishWatchWalletPassUpload", "cancelWatchWalletPassUpload",
        "removeWatchWalletPass",
        "getWatchReadinessState", "refreshWatchReadiness",
        "rebootWatch", "listWatchSysdiagnose", "collectWatchSysdiagnose",
        "getWatchUnlockStatus", "disableWatchUnlock",
        "startUnlockWatchWithPhone", "stopUnlockWatchWithPhone", "setUnlockWatchWhenWorn",
        "connectWatch", "disconnectWatch", "unpairWatch", "beginPairing", "beginOpticalPairing", "replacePairOptically", "resumeSetup", "submitPin", "selectDiscoveredWatch", "activationResponse",
        "confirmSetup", "auditStockBond", "importStockBond", "alignStockIdentity", "probeStockReconnect",
    )

    val stringArgKeys: List<String> = listOf(
        "faceId", "sourceFaceId", "title", "message", "sectionId", "sectionDisplayName",
        "setting", "packageName", "mode", "pairId", "epoch", "build", "uploadId", "sha256",
        "baselineHash", "pin", "action", "discoveryToken", "revision", "text", "ssid",
        "password", "security", "number", "timerId", "alarmId", "label", "bundleId", "payloadJson",
        "profileUuid", "androidPackage", "certSha256", "watchAppBundleId", "bindingId", "displayName",
        "anisetteMode", "companionAnisetteUrl", "accountType", "promptIdn", "uniqueId", "cities",
    )

    val booleanArgKeys: List<String> = listOf(
        "clear", "enabled", "soundEnabled", "hidden", "removeFromWatch", "skipInventoryCheck",
    )

    val intArgKeys: List<String> = listOf(
        "offset", "total", "challengeId", "screenOnMode", "alertLevel", "grouping",
        "hour", "minute", "days", "phoneId",
    )

    val longArgKeys: List<String> = listOf("byteOffset", "totalBytes")

    val byteArrayArgKeys: List<String> = listOf(
        "configuration", "archive", "chunk", "profileBytes",
        "appleIdUtf8", "passwordUtf8", "twoFactorCodeUtf8", "rawPasswordUtf8", "credentialUtf8",
    )

    val wipedByteArrayArgKeys: List<String> = listOf(
        "chunk", "profileBytes",
        "appleIdUtf8", "passwordUtf8", "twoFactorCodeUtf8", "rawPasswordUtf8", "credentialUtf8",
    )

    fun parseIntArgument(raw: Any?): Int? = when (raw) {
        is Byte -> raw.toInt()
        is Short -> raw.toInt()
        is Int -> raw
        is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
        else -> null
    }

    fun parseLongArgument(raw: Any?): Long? = when (raw) {
        is Byte -> raw.toLong()
        is Short -> raw.toLong()
        is Int -> raw.toLong()
        is Long -> raw
        else -> null
    }

    fun wipeSensitiveByteArrays(vararg buffers: ByteArray?) {
        for (buffer in buffers) {
            buffer?.fill(0)
        }
    }

    fun collectWipedByteArraysFrom(getByteArray: (String) -> ByteArray?): List<ByteArray> {
        val collected = ArrayList<ByteArray>(wipedByteArrayArgKeys.size)
        for (key in wipedByteArrayArgKeys) {
            getByteArray(key)?.let { collected.add(it) }
        }
        return collected
    }

    fun wipeAndStripSensitiveArgs(
        preCollected: List<ByteArray>,
        getByteArray: (String) -> ByteArray?,
        removeKey: (String) -> Unit,
    ) {
        for (buffer in preCollected) {
            buffer.fill(0)
        }
        for (key in wipedByteArrayArgKeys) {
            getByteArray(key)?.fill(0)
            removeKey(key)
        }
        removeKey("password")
        removeKey("companionAnisetteUrl")
    }

    sealed class ScalarValue {
        data class BoolValue(val value: Boolean) : ScalarValue()
        data class LongValue(val value: Long) : ScalarValue()
        data class DoubleValue(val value: Double) : ScalarValue()
        data class StringValue(val value: String) : ScalarValue()
    }

    /**
     * Parses a polymorphic scalar argument (`Boolean`, `Byte`/`Short`/`Int`/`Long`,
     * finite `Float`/`Double`, `String`) fail-closed without risking `ClassCastException`.
     */
    fun parseScalarValue(raw: Any?): ScalarValue? = when (raw) {
        is Boolean -> ScalarValue.BoolValue(raw)
        is Byte -> ScalarValue.LongValue(raw.toLong())
        is Short -> ScalarValue.LongValue(raw.toLong())
        is Int -> ScalarValue.LongValue(raw.toLong())
        is Long -> ScalarValue.LongValue(raw)
        is Float -> {
            val d = raw.toDouble()
            if (d.isFinite()) ScalarValue.DoubleValue(if (d == 0.0) 0.0 else d) else null
        }
        is Double -> {
            if (raw.isFinite()) ScalarValue.DoubleValue(if (raw == 0.0) 0.0 else raw) else null
        }
        is String -> ScalarValue.StringValue(raw)
        else -> null
    }

    fun writeScalarValue(target: Bundle, key: String, scalar: ScalarValue) {
        when (scalar) {
            is ScalarValue.BoolValue -> target.putBoolean(key, scalar.value)
            is ScalarValue.LongValue -> target.putLong(key, scalar.value)
            is ScalarValue.DoubleValue -> target.putDouble(key, scalar.value)
            is ScalarValue.StringValue -> target.putString(key, scalar.value)
        }
    }

    val validWatchUnlockActions: Set<String> = setOf("enable", "reset")

    internal data class WatchUnlockActivityLaunchSpec(
        val packageName: String,
        val className: String,
        val action: String,
    )

    fun parseWatchUnlockAction(rawArgs: Any?): String? {
        val rawAction = (rawArgs as? Map<*, *>)?.get("action") as? String ?: return null
        return rawAction.takeIf { it in validWatchUnlockActions }
    }

    fun resolveWatchUnlockActivityLaunch(
        bridgePackage: String,
        rawArgs: Any?,
    ): WatchUnlockActivityLaunchSpec? {
        val action = parseWatchUnlockAction(rawArgs) ?: return null
        return WatchUnlockActivityLaunchSpec(
            packageName = bridgePackage,
            className = "$bridgePackage.WatchUnlockSettingsActivity",
            action = action,
        )
    }

    fun parseStrictBooleanValueArgument(rawArgs: Any?): ScalarValue.BoolValue? {
        val map = rawArgs as? Map<*, *> ?: return null
        if (!map.containsKey("value")) return null
        val raw = map["value"] as? Boolean ?: return null
        return ScalarValue.BoolValue(raw)
    }

    fun parsePackagesArgument(raw: Any?): ArrayList<String>? {
        if (raw !is List<*> || raw.size > BridgeStateProjection.MAX_NOTIFICATION_APPS) return null
        val packages = ArrayList<String>(raw.size)
        for (item in raw) {
            if (item !is String) return null
            packages.add(item)
        }
        return packages
    }
}

/** Flutter engine adapter; Binder state and pending requests belong to its client. */
internal class CompanionFlutterBridge(private val activity: Activity, engine: FlutterEngine) {
    private var sink: EventChannel.EventSink? = null
    private var closed = false
    private val client = BridgeIpcClient(activity) { event -> sink?.success(event) }
    private val optical = OpticalDecoderClient(activity)
    private val methods = MethodChannel(engine.dartExecutor.binaryMessenger, "dev.applewatchandroid.companion/bridge")
    private val events = EventChannel(engine.dartExecutor.binaryMessenger, "dev.applewatchandroid.companion/events")

    init {
        methods.setMethodCallHandler(::handle)
        events.setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, eventSink: EventChannel.EventSink?) {
                sink = eventSink
                client.emitState()
                client.start()
            }
            override fun onCancel(arguments: Any?) { sink = null }
        })
        client.start()
    }

    private class ValidatedBridgeArguments(
        val rawArgs: Map<*, *>?,
        val packages: ArrayList<String>?,
        val scalarValue: CompanionBridgeContract.ScalarValue?,
    )

    private fun tryHandleOpticalCall(call: MethodCall, result: MethodChannel.Result): Boolean {
        val opticalResult = object : BridgeResult {
            override fun success(value: Any?) = result.success(value)
            override fun error(code: String, message: String, details: Any?) = result.error(code, message, details)
        }
        when (call.method) {
            "startOpticalDecoder" -> optical.start(
                call.argument<Int>("width") ?: 0,
                call.argument<Int>("height") ?: 0,
                opticalResult,
            )
            "processOpticalFrame" -> optical.frame(
                call.argument<ByteArray>("uv") ?: byteArrayOf(),
                opticalResult,
            )
            "stopOpticalDecoder" -> optical.stop(opticalResult)
            "discardOpticalCandidate" -> {
                optical.discard(call.argument<String>("opticalToken"))
                result.success(null)
            }
            else -> return false
        }
        return true
    }

    private fun tryHandlePermissionActivity(call: MethodCall, result: MethodChannel.Result): Boolean {
        if (call.method == "openWatchUnlockSettings") {
            val launch = CompanionBridgeContract.resolveWatchUnlockActivityLaunch(
                client.bridgePackage,
                call.arguments,
            )
            if (launch == null) {
                result.error("INVALID_ARGUMENT", "Invalid watch unlock action", null)
                return true
            }
            try {
                activity.startActivity(
                    Intent().setComponent(
                        ComponentName(launch.packageName, launch.className)
                    ).putExtra("action", launch.action)
                )
                result.success(mapOf("status" to "OPENED"))
            } catch (_: SecurityException) {
                result.error("UNAVAILABLE", "Bridge settings denied", null)
            } catch (_: android.content.ActivityNotFoundException) {
                result.error("UNAVAILABLE", "Update Bridge first", null)
            }
            return true
        }
        val permissionScope = when (call.method) {
            "requestContactsPermission" -> "contacts"
            "requestCalendarPermission" -> "calendar"
            "requestCallHistoryPermission" -> "callHistory"
            "requestSmsPermission" -> "sms"
            "requestSmsSendPermission" -> "smsSend"
            "requestCallPhonePermission" -> "calls"
            "requestPhoneFlashPermission" -> "flash"
            "requestNotificationAccess" -> "notifications"
            "requestHealthConnectPermissions" -> "healthConnect"
            "requestConnectionPermissions" -> "connection"
            else -> return false
        }
        try {
            activity.startActivity(
                Intent().setComponent(
                    ComponentName(
                        client.bridgePackage,
                        "${client.bridgePackage}.BridgePermissionActivity",
                    )
                ).putExtra("scope", permissionScope)
            )
            result.success(mapOf("status" to "OPENED"))
        } catch (_: SecurityException) {
            result.error("UNAVAILABLE", "Bridge permission screen denied", null)
        } catch (_: android.content.ActivityNotFoundException) {
            result.error("UNAVAILABLE", "Update Bridge first", null)
        }
        return true
    }

    private fun validateAndExtractArguments(
        call: MethodCall,
        result: MethodChannel.Result,
    ): ValidatedBridgeArguments? {
        val rawPackages = call.argument<Any>("packages")
        val validatedPackages = if (call.method == "getNotificationAppIcons" || rawPackages != null) {
            CompanionBridgeContract.parsePackagesArgument(rawPackages) ?: run {
                result.error("REJECTED", "Invalid packages list", null)
                return null
            }
        } else null
        if (call.method == "setNativeMonogram") {
            val args = call.arguments as? Map<*, *>
            val text = args?.get("text") as? String
            val revision = args?.get("revision") as? String
            if (text == null || text.length !in 1..5
                || revision == null || !revision.matches(Regex("[0-9a-f]{64}"))) {
                result.error("REJECTED", "Invalid monogram change", null)
                return null
            }
        }
        if (call.method == "setNativePigmentVisibility") {
            val names = call.argument<Any>("expectedNames")
            val changes = call.argument<Any>("changes")
            val timestamp = call.argument<Any>("sourceTimestamp")
            val automaticNames = call.argument<Any>("expectedAutomaticNames")
            val automaticTimestamp = call.argument<Any>("automaticTimestamp")
            if (names !is List<*> || names.size > 1023 || names.any { it !is String }
                || changes !is Map<*, *> || changes.isEmpty() || changes.size > 1023
                || changes.any { (key, value) -> key !is String || value !is Boolean }
                || timestamp !is Double || !timestamp.isFinite()
                || automaticNames !is List<*> || automaticNames.size > 1023 || automaticNames.any { it !is String }
                || automaticTimestamp !is Double || !automaticTimestamp.isFinite()) {
                result.error("REJECTED", "Invalid color preference change", null)
                return null
            }
        }
        val rawArgs = call.arguments as? Map<*, *>
        val hasValueArg = rawArgs != null && rawArgs.containsKey("value")
        val rawValueArg = if (hasValueArg) rawArgs["value"] else null
        if (call.method == "setWatchSetting") {
            val settingName = rawArgs?.get("setting") as? String
            if (settingName.isNullOrEmpty() || !hasValueArg || rawValueArg == null) {
                result.error("INVALID_ARGUMENT", "Missing watch setting or value", null)
                return null
            }
        }
        if (call.method == "setUnlockWatchWhenWorn" || call.method == "setCalendarEnabled") {
            val boolValue = CompanionBridgeContract.parseStrictBooleanValueArgument(rawArgs)
            if (boolValue == null) {
                result.error("INVALID_ARGUMENT", "Missing or non-boolean value", null)
                return null
            }
            return ValidatedBridgeArguments(rawArgs, validatedPackages, boolValue)
        }
        val parsedValueArg: CompanionBridgeContract.ScalarValue? = if (hasValueArg && rawValueArg != null) {
            CompanionBridgeContract.parseScalarValue(rawValueArg) ?: run {
                result.error("INVALID_ARGUMENT", "Unsupported scalar value", null)
                return null
            }
        } else null
        return ValidatedBridgeArguments(rawArgs, validatedPackages, parsedValueArg)
    }

    private fun buildIpcArgsBundle(call: MethodCall, validated: ValidatedBridgeArguments): Bundle {
        val rawArgs = validated.rawArgs
        return Bundle().apply {
            putString("method", call.method)
            for (key in CompanionBridgeContract.stringArgKeys) {
                val raw = if (rawArgs != null) rawArgs[key] as? String else call.argument<String>(key)
                raw?.let { putString(key, it) }
            }
            for (key in CompanionBridgeContract.booleanArgKeys) {
                val raw = if (rawArgs != null) rawArgs[key] as? Boolean else call.argument<Boolean>(key)
                raw?.let { putBoolean(key, it) }
            }
            validated.scalarValue?.let { CompanionBridgeContract.writeScalarValue(this, "value", it) }
            call.argument<Number>("seconds")?.let { putDouble("seconds", it.toDouble()) }
            call.argument<List<*>>("strategies")?.let { raw ->
                val ints = raw.mapNotNull { (it as? Number)?.toInt() }
                if (ints.size == raw.size && ints.isNotEmpty() && ints.size <= 4) {
                    putIntArray("strategies", ints.toIntArray())
                }
            }
            call.argument<List<String>>("faceIds")?.let { putStringArrayList("faceIds", ArrayList(it)) }
            validated.packages?.let { putStringArrayList("packages", it) }
            if (call.method == "setNativePigmentVisibility") {
                putDouble("sourceTimestamp", call.argument<Double>("sourceTimestamp")!!)
                putStringArrayList("expectedNames", ArrayList(call.argument<List<String>>("expectedNames")!!))
                putDouble("automaticTimestamp", call.argument<Double>("automaticTimestamp")!!)
                putStringArrayList("expectedAutomaticNames", ArrayList(call.argument<List<String>>("expectedAutomaticNames")!!))
                putBundle("changes", Bundle().apply {
                    for ((key, value) in call.argument<Map<String, Boolean>>("changes")!!) putBoolean(key, value)
                })
            }
            for (key in CompanionBridgeContract.byteArrayArgKeys) {
                call.argument<ByteArray>(key)?.let { putByteArray(key, it) }
            }
            for (key in CompanionBridgeContract.intArgKeys) {
                val raw = if (rawArgs != null) rawArgs[key] else call.argument<Any>(key)
                CompanionBridgeContract.parseIntArgument(raw)?.let { putInt(key, it) }
            }
            for (key in CompanionBridgeContract.longArgKeys) {
                val raw = if (rawArgs != null) rawArgs[key] else call.argument<Any>(key)
                CompanionBridgeContract.parseLongArgument(raw)?.let { putLong(key, it) }
            }
            call.argument<Map<String, String>>("credentials")?.let { values ->
                putBundle("credentials", Bundle().apply {
                    for ((key, value) in values) putString(key, value)
                })
            }
        }
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (tryHandleOpticalCall(call, result)) return
        if (call.method == "getState") {
            result.success(client.observedState)
            return
        }
        if (tryHandlePermissionActivity(call, result)) return
        if (call.method !in CompanionBridgeContract.allowedBridgeMethods) {
            result.error("UNIMPLEMENTED", "This Watch operation has no verified implementation yet", null)
            return
        }
        val validated = validateAndExtractArguments(call, result) ?: return
        val args = buildIpcArgsBundle(call, validated)
        val sensitiveBuffers = CompanionBridgeContract.collectWipedByteArraysFrom(args::getByteArray)
        var opticalCode: ByteArray? = null
        try {
            if (call.method in setOf("beginOpticalPairing", "replacePairOptically")) {
                val token = call.argument<String>("opticalToken")
                val payload = token?.let { optical.take(it) }
                if (payload == null) {
                    result.error("EXPIRED", "Scan the Watch again before pairing", null)
                    return
                }
                opticalCode = payload
                args.putByteArray("opticalCode", payload)
            }
            client.send(3, args, object : BridgeResult {
                override fun success(value: Any?) = result.success(value)
                override fun error(code: String, message: String, details: Any?) = result.error(code, message, details)
            })
        } finally {
            CompanionBridgeContract.wipeSensitiveByteArrays(opticalCode)
            args.remove("opticalCode")
            CompanionBridgeContract.wipeAndStripSensitiveArgs(
                sensitiveBuffers,
                args::getByteArray,
                args::remove,
            )
        }
    }

    fun resume() = client.resume()
    fun close() {
        if (closed) return
        closed = true
        sink = null
        client.close()
        optical.close()
        methods.setMethodCallHandler(null)
        events.setStreamHandler(null)
    }
}
