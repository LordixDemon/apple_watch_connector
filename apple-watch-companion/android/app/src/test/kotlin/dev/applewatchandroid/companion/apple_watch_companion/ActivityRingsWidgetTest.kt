package dev.applewatchandroid.companion.apple_watch_companion

import android.content.Context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger
import java.util.TimeZone
import java.util.UUID

class ActivityRingsWidgetTest {
    private val base = ActivityRingsSnapshot(
        dateIso = "2026-12-29",
        generatedAtMs = 1_800_000_000_000L,
        activeEnergyKcal = 692.5,
        activeEnergyGoalKcal = 900.0,
        exerciseMinutes = 15.0,
        exerciseGoalMinutes = 45.0,
        standHours = 13,
        standHourGoal = 12,
        ringsPaused = false,
    )

    // -------------------------------------------------------------------------
    // Snapshot Codec & Policy
    // -------------------------------------------------------------------------

    @Test
    fun channelUpdateParsesValidNineKeysAndOptionalBooleanAllowOlder() {
        val baseMap = mapOf(
            "dateIso" to "2026-12-29",
            "generatedAtMs" to 1_800_000_000_000L,
            "activeEnergyKcal" to 692.5,
            "activeEnergyGoalKcal" to 900.0,
            "exerciseMinutes" to 15.0,
            "exerciseGoalMinutes" to 45.0,
            "standHours" to 13,
            "standHourGoal" to 12,
            "ringsPaused" to false,
        )

        val defaultUpdate = ActivityRingsSnapshotCodec.fromChannelUpdate(baseMap)
        assertEquals(base, defaultUpdate.snapshot)
        assertFalse(defaultUpdate.allowOlder)

        val explicitTrue = ActivityRingsSnapshotCodec.fromChannelUpdate(baseMap + ("allowOlder" to true))
        assertEquals(base, explicitTrue.snapshot)
        assertTrue(explicitTrue.allowOlder)

        val explicitFalse = ActivityRingsSnapshotCodec.fromChannelUpdate(baseMap + ("allowOlder" to false))
        assertFalse(explicitFalse.allowOlder)

        // Rejects non-boolean allowOlder (including null) and unknown keys.
        for (badFlag in listOf(null, "true", 1, 0, listOf(true))) {
            assertThrows(IllegalArgumentException::class.java) {
                ActivityRingsSnapshotCodec.fromChannelUpdate(baseMap + ("allowOlder" to badFlag))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActivityRingsSnapshotCodec.fromChannelUpdate(baseMap + ("pairId" to "secret"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActivityRingsSnapshotCodec.fromChannelMap(baseMap + ("allowOlder" to true))
        }
    }

    @Test
    fun healthDashboardJsonParsesDecimalsBigDecimalAndMissingGoals() {
        // org.json:json:20240303 parses decimal literals like 692.5 as BigDecimal.
        val raw = """
            {
              "schemaVersion": 2,
              "generatedAtMs": 1800000000000,
              "activity": {
                "dateIso": "2026-12-29",
                "activeEnergyKcal": 692.5,
                "activeEnergyGoalKcal": 900.0,
                "exerciseMinutes": 15.0,
                "exerciseGoalMinutes": 45.0,
                "standHours": 13,
                "standHourGoal": 12,
                "ringsPaused": false
              }
            }
        """.trimIndent()
        assertEquals(base, ActivityRingsSnapshotCodec.fromHealthDashboardJson(raw))

        val partial = """
            {"generatedAtMs":123,"activity":{
              "dateIso":"2026-12-29","activeEnergyKcal":485.25,"activeEnergyGoalKcal":600,
              "standHours":9,"ringsPaused":false
            }}
        """.trimIndent()
        val parsed = ActivityRingsSnapshotCodec.fromHealthDashboardJson(partial)!!
        assertEquals(485.25, parsed.activeEnergyKcal!!, 0.0)
        assertEquals(600.0, parsed.activeEnergyGoalKcal!!, 0.0)
        assertNull(parsed.exerciseMinutes)
        assertNull(parsed.exerciseGoalMinutes)
        assertEquals(9, parsed.standHours)
        assertNull(parsed.standHourGoal)
        assertEquals(123L, parsed.generatedAtMs)
    }

    @Test
    fun supportsDst25HourStandAndExerciseBoundsAndRejectsOversizedValues() {
        val dstJson = """
            {
              "generatedAtMs": 1800000000000,
              "activity": {
                "dateIso": "2024-02-29",
                "activeEnergyKcal": 50000.0,
                "activeEnergyGoalKcal": 50000.0,
                "exerciseMinutes": 1500.0,
                "exerciseGoalMinutes": 10000.0,
                "standHours": 25,
                "standHourGoal": 25
              }
            }
        """.trimIndent()
        val dst = ActivityRingsSnapshotCodec.fromHealthDashboardJson(dstJson)
        assertNotNull(dst)
        assertEquals("2024-02-29", dst!!.dateIso)
        assertEquals(50_000.0, dst.activeEnergyKcal!!, 0.0)
        assertEquals(1_500.0, dst.exerciseMinutes!!, 0.0)
        assertEquals(25, dst.standHours)
        assertEquals(25, dst.standHourGoal)

        // Values above upper bounds are rejected.
        assertNull(ActivityRingsSnapshotCodec.fromHealthDashboardJson("""{"activity":{"standHours":31}}"""))
        assertNull(ActivityRingsSnapshotCodec.fromHealthDashboardJson("""{"activity":{"exerciseMinutes":10000.5}}"""))
        assertNull(ActivityRingsSnapshotCodec.fromHealthDashboardJson("""{"activity":{"activeEnergyKcal":50000.1}}"""))
        assertNull(ActivityRingsSnapshotCodec.fromHealthDashboardJson(" ".repeat(131_073)))

        val hugeJson = """{"activity":{"standHours":1,"pad":"${"a".repeat(131_072)}"}}"""
        assertNull(ActivityRingsSnapshotCodec.fromHealthDashboardJson(hugeJson))
    }

    @Test
    fun optionalGoalsCoerceZeroOrOutOfRangeToNullWhileWrongTypesThrow() {
        // Channel map coerces zero/negative/out-of-range numeric goals to null.
        val coercedFromChannel = ActivityRingsSnapshotCodec.fromChannelMap(
            mapOf(
                "dateIso" to "2026-12-29",
                "activeEnergyKcal" to 400.0,
                "activeEnergyGoalKcal" to 0,
                "exerciseMinutes" to 20.0,
                "exerciseGoalMinutes" to 20_000.0,
                "standHours" to 8,
                "standHourGoal" to 31,
            ),
        )
        assertEquals(400.0, coercedFromChannel.activeEnergyKcal!!, 0.0)
        assertNull(coercedFromChannel.activeEnergyGoalKcal)
        assertNull(coercedFromChannel.exerciseGoalMinutes)
        assertNull(coercedFromChannel.standHourGoal)

        // HealthDashboard JSON also coerces zero/negative/out-of-range goals to null.
        val coercedFromJson = ActivityRingsSnapshotCodec.fromHealthDashboardJson(
            """
            {
              "activity": {
                "activeEnergyKcal": 400.0,
                "activeEnergyGoalKcal": -50,
                "exerciseMinutes": 20.0,
                "exerciseGoalMinutes": 99999.5,
                "standHours": 8,
                "standHourGoal": 0
              }
            }
            """.trimIndent(),
        )
        assertNotNull(coercedFromJson)
        assertNull(coercedFromJson!!.activeEnergyGoalKcal)
        assertNull(coercedFromJson.exerciseGoalMinutes)
        assertNull(coercedFromJson.standHourGoal)

        // Extreme subnormal BigDecimal goals that underflow toDouble() to 0.0 coerce to null.
        val coercedSubnormal = ActivityRingsSnapshotCodec.fromChannelMap(
            mapOf(
                "activeEnergyKcal" to 400.0,
                "activeEnergyGoalKcal" to BigDecimal("1e-500"),
                "exerciseMinutes" to 20.0,
                "exerciseGoalMinutes" to BigDecimal("1e-500"),
            ),
        )
        assertNull(coercedSubnormal.activeEnergyGoalKcal)
        assertNull(coercedSubnormal.exerciseGoalMinutes)
        val coercedSubnormalJson = ActivityRingsSnapshotCodec.fromHealthDashboardJson(
            """{"activity":{"activeEnergyKcal":400.0,"activeEnergyGoalKcal":1e-500}}""",
        )
        assertNotNull(coercedSubnormalJson)
        assertNull(coercedSubnormalJson!!.activeEnergyGoalKcal)

        // Wrong non-numeric types (or BigInteger / NaN / fractional stand goal) fail-closed.
        for (badGoal in listOf("600", true, BigInteger.TEN, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                ActivityRingsSnapshotCodec.fromChannelMap(
                    mapOf("activeEnergyKcal" to 100.0, "activeEnergyGoalKcal" to badGoal),
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActivityRingsSnapshotCodec.fromChannelMap(
                mapOf("standHours" to 8, "standHourGoal" to "12"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ActivityRingsSnapshotCodec.fromChannelMap(
                mapOf("standHours" to 8, "standHourGoal" to 12.5),
            )
        }
        assertNull(
            ActivityRingsSnapshotCodec.fromHealthDashboardJson(
                """{"activity":{"activeEnergyKcal":100,"activeEnergyGoalKcal":"600"}}""",
            ),
        )
        assertNull(
            ActivityRingsSnapshotCodec.fromHealthDashboardJson(
                """{"activity":{"standHours":8,"standHourGoal":true}}""",
            ),
        )
    }

    @Test
    fun exactLongPrecisionPreservesAbove2To53AndRejectsBigIntegerOrFractional() {
        val above2To53 = 9_007_199_254_740_993L // 2^53 + 1 (not exactly representable as Double)
        val nearMax = Long.MAX_VALUE - 1L

        val fromChannel = ActivityRingsSnapshotCodec.fromChannelMap(
            mapOf("standHours" to 5, "generatedAtMs" to above2To53),
        )
        assertEquals(above2To53, fromChannel.generatedAtMs)

        val fromNearMax = ActivityRingsSnapshotCodec.fromChannelMap(
            mapOf("standHours" to 5, "generatedAtMs" to nearMax),
        )
        assertEquals(nearMax, fromNearMax.generatedAtMs)

        val fromBigDecimal = ActivityRingsSnapshotCodec.fromChannelMap(
            mapOf("standHours" to 5, "generatedAtMs" to BigDecimal("9007199254740993.00")),
        )
        assertEquals(above2To53, fromBigDecimal.generatedAtMs)

        val fromWholeDouble = ActivityRingsSnapshotCodec.fromChannelMap(
            mapOf("standHours" to 5, "generatedAtMs" to 1_800_000_000_000.0),
        )
        assertEquals(1_800_000_000_000L, fromWholeDouble.generatedAtMs)

        val fromJson = ActivityRingsSnapshotCodec.fromHealthDashboardJson(
            """{"generatedAtMs":$above2To53,"activity":{"standHours":5}}""",
        )!!
        assertEquals(above2To53, fromJson.generatedAtMs)

        // Reject BigInteger, negative, fractional, non-finite, and >= 2^63 / > Long.MAX_VALUE.
        val badTimestamps = listOf<Any>(
            BigInteger.valueOf(1_800_000_000_000L),
            -1L,
            123.5,
            BigDecimal("123.5"),
            BigDecimal("9223372036854775808"), // Long.MAX_VALUE + 1
            Double.NaN,
            Double.POSITIVE_INFINITY,
            9223372036854775808.0, // 2^63 (would saturate toLong())
            "1800000000000",
        )
        for (bad in badTimestamps) {
            assertThrows(IllegalArgumentException::class.java) {
                ActivityRingsSnapshotCodec.fromChannelMap(
                    mapOf("standHours" to 5, "generatedAtMs" to bad),
                )
            }
        }
        // Huge JSON integer parsed as BigInteger by org.json is rejected.
        assertNull(
            ActivityRingsSnapshotCodec.fromHealthDashboardJson(
                """{"generatedAtMs":999999999999999999999999,"activity":{"standHours":5}}""",
            ),
        )
    }

    @Test
    fun strictCalendarValidationRejectsImpossibleDates() {
        assertTrue(ActivityRingsSnapshotCodec.isValidDateIso("2024-02-29"))
        assertTrue(ActivityRingsSnapshotCodec.isValidDateIso("2026-12-31"))
        assertFalse(ActivityRingsSnapshotCodec.isValidDateIso("2026-02-29"))
        assertFalse(ActivityRingsSnapshotCodec.isValidDateIso("2026-04-31"))
        assertFalse(ActivityRingsSnapshotCodec.isValidDateIso("2026-13-01"))
        assertFalse(ActivityRingsSnapshotCodec.isValidDateIso("2026-00-10"))
        assertFalse(ActivityRingsSnapshotCodec.isValidDateIso("0000-01-01"))
        assertFalse(ActivityRingsSnapshotCodec.isValidDateIso("../today"))

        assertThrows(IllegalArgumentException::class.java) {
            ActivityRingsSnapshotCodec.fromChannelMap(
                mapOf("dateIso" to "2026-02-29", "standHours" to 5),
            )
        }
        val fromJson = ActivityRingsSnapshotCodec.fromHealthDashboardJson(
            """{"activity":{"dateIso":"2026-02-29","standHours":5}}""",
        )!!
        assertNull(fromJson.dateIso)
        assertEquals(5, fromJson.standHours)
    }

    @Test
    fun storeJsonRoundTripsAndPolicyHandlesSameContentStalenessAndAllowOlder() {
        val stored = base.copy(updatedAtMs = 1_800_000_123_000L)
        val encoded = ActivityRingsSnapshotCodec.toJson(stored)
        assertEquals(stored, ActivityRingsSnapshotCodec.fromJson(encoded))
        assertNull(ActivityRingsSnapshotCodec.fromJson("""{"schemaVersion":2}"""))
        assertNull(ActivityRingsSnapshotCodec.fromJson("{"))

        // Identical content does not rewrite or bump updatedAtMs.
        val existing = base.copy(updatedAtMs = 1000L)
        assertTrue(existing.sameContent(base))
        assertNull(ActivityRingsSnapshotCodec.resolve(existing, base, allowOlder = false, nowMs = 2000L))
        assertNull(ActivityRingsSnapshotCodec.resolve(existing, base, allowOlder = true, nowMs = 2000L))

        // Newer snapshot is accepted; older snapshot rejected unless allowOlder = true.
        val newer = base.copy(activeEnergyKcal = 750.0, generatedAtMs = 1_800_000_100_000L)
        assertEquals(
            newer.copy(updatedAtMs = 3000L),
            ActivityRingsSnapshotCodec.resolve(existing, newer, allowOlder = false, nowMs = 3000L),
        )
        val older = base.copy(activeEnergyKcal = 500.0, generatedAtMs = 1_799_999_000_000L)
        assertNull(ActivityRingsSnapshotCodec.resolve(existing, older, allowOlder = false, nowMs = 4000L))
        assertEquals(
            older.copy(updatedAtMs = 4000L),
            ActivityRingsSnapshotCodec.resolve(existing, older, allowOlder = true, nowMs = 4000L),
        )

        // Goals-only snapshot without observed values is never persisted.
        val goalsOnly = ActivityRingsSnapshot(activeEnergyGoalKcal = 900.0, standHourGoal = 12)
        assertFalse(goalsOnly.hasRingValues)
        assertNull(ActivityRingsSnapshotCodec.resolve(null, goalsOnly, allowOlder = true, nowMs = 1000L))

        // Staleness and timezone checks.
        assertFalse(base.isStaleForDay("2026-12-29"))
        assertTrue(base.isStaleForDay("2026-12-30"))
        val pausedYesterday = base.copy(dateIso = "2026-12-28", ringsPaused = true)
        val status = ActivityRingsWidgetPolicy.statusFor(pausedYesterday, 1_800_000_000_000L, "2026-12-29")
        assertTrue(status.paused)
        assertTrue(status.stale)

        val undatedOld = base.copy(dateIso = null, updatedAtMs = 1_800_000_000_000L - 25L * 3_600_000L)
        assertTrue(undatedOld.isStaleForDay("2026-12-29", nowMs = 1_800_000_000_000L))

        // 2026-01-15T02:00:00Z -> UTC is 15th, America/Los_Angeles is 14th.
        val utcInstant = 1_768_442_400_000L
        assertEquals("2026-01-15", ActivityRingsWidgetPolicy.todayIso(utcInstant, TimeZone.getTimeZone("UTC")))
        assertEquals(
            "2026-01-14",
            ActivityRingsWidgetPolicy.todayIso(utcInstant, TimeZone.getTimeZone("America/Los_Angeles")),
        )
    }

    // -------------------------------------------------------------------------
    // Renderer RingGeometry
    // -------------------------------------------------------------------------

    @Test
    fun ringGeometryClampsProgress0To300PercentAndNeverFabricates() {
        assertNull(RingGeometry.progress(null, 900, paused = false))
        assertNull(RingGeometry.progress(692, null, paused = false))
        assertNull(RingGeometry.progress(692, 0, paused = false))
        assertNull(RingGeometry.progress(0, 900, paused = false))
        assertNull(RingGeometry.progress(692, 900, paused = true))

        assertEquals(RingProgress(0.5f, 0f), RingGeometry.progress(450, 900, paused = false))
        assertEquals(RingProgress(692f / 900f, 0f), RingGeometry.progress(692, 900, paused = false))

        val exact100 = RingGeometry.progress(12, 12, paused = false)!!
        assertEquals(1f, exact100.primaryFraction, 0.0f)
        assertEquals(0.34f, exact100.overFraction, 0.0001f)

        val stand13Of12 = RingGeometry.progress(13, 12, paused = false)!!
        assertEquals(1f, stand13Of12.primaryFraction, 0.0f)
        assertEquals(0.34f + (1f / 12f) * 0.14f, stand13Of12.overFraction, 0.0001f)

        for (ratio in listOf(2.0, 3.0, 5.5)) {
            val capped = RingGeometry.progress(ratio * 100.0, 100.0, paused = false)!!
            assertEquals(1f, capped.primaryFraction, 0.0f)
            assertEquals(0.48f, capped.overFraction, 0.0001f)
        }
    }

    @Test
    fun ringGeometryShadowFollowsClockwiseForwardTangentAcrossAllFourQuadrants() {
        val stroke = 20f
        val expectedDist = stroke * RingGeometry.SHADOW_OFFSET_FACTOR // 2.8f

        // 12 o'clock (-90°): clockwise forward is +X (right)
        val at12 = RingGeometry.computeShadowOffset(-90f, stroke)
        assertEquals(expectedDist, at12.dx, 1e-4f)
        assertEquals(0f, at12.dy, 1e-4f)

        // 3 o'clock (0°): clockwise forward is +Y (down)
        val at3 = RingGeometry.computeShadowOffset(0f, stroke)
        assertEquals(0f, at3.dx, 1e-4f)
        assertEquals(expectedDist, at3.dy, 1e-4f)

        // 6 o'clock (+90°): clockwise forward is -X (left)
        val at6 = RingGeometry.computeShadowOffset(90f, stroke)
        assertEquals(-expectedDist, at6.dx, 1e-4f)
        assertEquals(0f, at6.dy, 1e-4f)

        // 9 o'clock (180°): clockwise forward is -Y (up)
        val at9 = RingGeometry.computeShadowOffset(180f, stroke)
        assertEquals(0f, at9.dx, 1e-4f)
        assertEquals(-expectedDist, at9.dy, 1e-4f)

        // Blur radius scales with stroke and clamps >= 0.5f.
        assertEquals(4.4f, RingGeometry.computeBlurRadius(20f), 1e-4f)
        assertEquals(0.5f, RingGeometry.computeBlurRadius(1f), 1e-4f)
        assertEquals(0.5f, RingGeometry.computeBlurRadius(0f), 1e-4f)

        // Concentric layout spec stays positive and strictly decreasing.
        val spec = RingGeometry.computeRingSpec(sizeDp = 84, bitmapPx = 252)
        assertTrue(spec.outerRadius > spec.middleRadius)
        assertTrue(spec.middleRadius > spec.innerRadius)
        assertTrue(spec.innerRadius > spec.stroke / 2f)
        assertEquals(ActivityRingsWidgetRenderer.MAX_BITMAP_PX, RingGeometry.bitmapPxFor(110, 4.0f))
    }

    // -------------------------------------------------------------------------
    // ActivityRingsBridgeRefresher (GET_STATE, single-flight, cooldown, cleanup)
    // -------------------------------------------------------------------------

    @Test
    fun bridgeRefresherUsesGetStateNeverSubscribeAndValidatesReplyFields() {
        var nowMs = 0L // Clock at 0 verifies Long.MIN_VALUE initial timestamp does not false-cooldown!
        val sentRequests = mutableListOf<BridgeStateRequest>()
        var nextReplyBuilder: ((BridgeStateRequest) -> BridgeStateReply?) = { req ->
            BridgeStateReply(
                what = BridgeRefresherCore.MSG_RESPONSE,
                version = 1,
                requestId = req.requestId,
                status = "OBSERVED",
                connected = true,
                healthPresent = true,
                healthDashboardJson = """{"generatedAtMs":500,"activity":{"standHours":10}}""",
            )
        }
        val refresher = BridgeRefresherCore(
            transport = object : BridgeStateTransport {
                override fun requestState(
                    context: Context?,
                    request: BridgeStateRequest,
                    onReply: (BridgeStateReply?) -> Unit,
                ) {
                    sentRequests.add(request)
                    onReply(nextReplyBuilder(request))
                }
            },
            elapsedRealtimeMs = { nowMs },
        )

        var received: String? = null
        refresher.refresh(null) { received = it }
        assertEquals(1, sentRequests.size)
        assertEquals(BridgeRefresherCore.MSG_GET_STATE, sentRequests[0].what)
        assertEquals(1, sentRequests[0].version)
        assertEquals(BridgeRefresherCore.TIMEOUT_MS, sentRequests[0].timeoutMs)
        assertEquals(UUID.fromString(sentRequests[0].requestId).toString(), sentRequests[0].requestId)
        assertEquals("""{"generatedAtMs":500,"activity":{"standHours":10}}""", received)

        // Cooldown active at +1999 ms -> skipped without invoking transport, callback still fired!
        nowMs = 1_999L
        var cooldownInvoked = false
        var cooldownResult: String? = "sentinel"
        refresher.refresh(null) {
            cooldownInvoked = true
            cooldownResult = it
        }
        assertTrue(cooldownInvoked)
        assertNull(cooldownResult)
        assertEquals(1, sentRequests.size)

        // At +2000 ms cooldown expired -> executes again, rejects bad replies fail-closed.
        val badReplies: List<(BridgeStateRequest) -> BridgeStateReply?> = listOf(
            { req -> BridgeStateReply(102, 1, req.requestId, "OBSERVED", true, true, """{"a":1}""") },
            { req -> BridgeStateReply(101, 2, req.requestId, "OBSERVED", true, true, """{"a":1}""") },
            { _ -> BridgeStateReply(101, 1, UUID.randomUUID().toString(), "OBSERVED", true, true, """{"a":1}""") },
            { req -> BridgeStateReply(101, 1, req.requestId, "SUBSCRIBED", true, true, """{"a":1}""") },
            { req -> BridgeStateReply(101, 1, req.requestId, "OBSERVED", false, true, """{"a":1}""") },
            { req -> BridgeStateReply(101, 1, req.requestId, "OBSERVED", true, false, """{"a":1}""") },
            { req -> BridgeStateReply(101, 1, req.requestId, "OBSERVED", true, true, "x".repeat(131_073)) },
            { _ -> null }, // timeout / bind failure
        )
        for (builder in badReplies) {
            nowMs += BridgeRefresherCore.COOLDOWN_MS
            nextReplyBuilder = builder
            var out: String? = "sentinel"
            refresher.refresh(null) { out = it }
            assertNull(out)
        }
        assertEquals(1 + badReplies.size, sentRequests.size)
    }

    @Test
    fun bridgeRefresherCoalescesConcurrentCallersAndRecoversFromTransportFailure() {
        var nowMs = 5_000L
        var transportCalls = 0
        var deferredCallback: ((BridgeStateReply?) -> Unit)? = null
        var lastRequest: BridgeStateRequest? = null

        val refresher = BridgeRefresherCore(
            transport = object : BridgeStateTransport {
                override fun requestState(
                    context: Context?,
                    request: BridgeStateRequest,
                    onReply: (BridgeStateReply?) -> Unit,
                ) {
                    transportCalls++
                    lastRequest = request
                    deferredCallback = onReply
                }
            },
            elapsedRealtimeMs = { nowMs },
        )

        val results = mutableListOf<String?>()
        refresher.refresh(null) { results.add("w1:$it") }
        refresher.refresh(null) { throw IllegalStateException("boom") }
        refresher.refresh(null) { results.add("w3:$it") }
        assertEquals(1, transportCalls)
        assertTrue(results.isEmpty())

        // Deliver reply -> all waiters receive it even if one throws.
        deferredCallback!!.invoke(
            BridgeStateReply(
                what = BridgeRefresherCore.MSG_RESPONSE,
                version = 1,
                requestId = lastRequest!!.requestId,
                status = "OBSERVED",
                connected = true,
                healthPresent = true,
                healthDashboardJson = """{"activity":{"standHours":12}}""",
            ),
        )
        assertEquals(
            listOf(
                """w1:{"activity":{"standHours":12}}""",
                """w3:{"activity":{"standHours":12}}""",
            ),
            results,
        )

        // Throwing transport cleans up inFlight and notifies waiter with null.
        val throwingRefresher = BridgeRefresherCore(
            transport = object : BridgeStateTransport {
                override fun requestState(
                    context: Context?,
                    request: BridgeStateRequest,
                    onReply: (BridgeStateReply?) -> Unit,
                ) {
                    throw SecurityException("denied")
                }
            },
            elapsedRealtimeMs = { nowMs },
        )
        var errorOut: String? = "sentinel"
        throwingRefresher.refresh(null) { errorOut = it }
        assertNull(errorOut)
    }

    // -------------------------------------------------------------------------
    // ActivityRingsWidgetProvider helpers (2D LayoutBucket & ID validation)
    // -------------------------------------------------------------------------

    @Test
    fun layoutBucketSelectsCompactMediumAndStandardIn2D() {
        assertEquals(LayoutBucket.MEDIUM, LayoutBucket.select(0, 0))
        assertEquals(LayoutBucket.MEDIUM, LayoutBucket.select(340, 110))
        assertEquals(LayoutBucket.MEDIUM, LayoutBucket.select(260, 110))
        assertEquals(LayoutBucket.MEDIUM, LayoutBucket.select(300, 140))
        assertEquals(LayoutBucket.STANDARD, LayoutBucket.select(340, 140))
        assertEquals(LayoutBucket.STANDARD, LayoutBucket.select(320, 136))
        assertEquals(LayoutBucket.STANDARD, LayoutBucket.select(0, 140))
        assertEquals(LayoutBucket.COMPACT, LayoutBucket.select(250, 110))
        assertEquals(LayoutBucket.COMPACT, LayoutBucket.select(259, 140))
        assertEquals(LayoutBucket.COMPACT, LayoutBucket.select(320, 100))
        assertEquals(LayoutBucket.COMPACT, LayoutBucket.select(320, 109))
    }

    @Test
    fun filterRegisteredIdsRejectsSpoofedIdsAndDeduplicates() {
        assertArrayEquals(
            intArrayOf(7, 3),
            filterRegisteredIds(intArrayOf(99, 7, 7, 42, 3), intArrayOf(3, 7, 11)),
        )
        assertArrayEquals(
            IntArray(0),
            filterRegisteredIds(intArrayOf(100, 200), intArrayOf(1, 2)),
        )
        assertArrayEquals(
            IntArray(0),
            filterRegisteredIds(intArrayOf(1), IntArray(0)),
        )
    }
}
