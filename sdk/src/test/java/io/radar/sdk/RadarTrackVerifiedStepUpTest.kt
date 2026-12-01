package io.radar.sdk

import android.content.Context
import android.location.Location
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.radar.sdk.helpers.RadarApiHelperMock
import io.radar.sdk.helpers.RadarMockLocationProvider
import io.radar.sdk.helpers.RadarPermissionsHelperMock
import io.radar.sdk.helpers.RadarSDKFraudMock
import io.radar.sdk.helpers.RadarTestUtils
import io.radar.sdk.model.RadarVerificationLevel
import io.radar.sdk.model.RadarVerifiedLocationToken
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The step-up link: a precise trackVerified call sends the `_id` of the IP-only check that asked for it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RadarTrackVerifiedStepUpTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val apiHelper = RadarApiHelperMock()
    private val fraudMock = RadarSDKFraudMock()
    private val locationClient = RadarMockLocationProvider()
    private val permissions = RadarPermissionsHelperMock()
    private val originalFraud = RadarSDKFraud.shared
    private var previousVerificationManager: Any? = null

    @Before
    fun setUp() {
        Radar.logger = RadarLogger(context)
        Radar.apiClient = RadarApiClient(context, Radar.logger)
        Radar.apiClient.apiHelper = apiHelper
        Radar.initialize(context, "prj_test_pk_0000000000000000000000000000000000000000")

        Radar.locationManager.locationClient = locationClient
        Radar.locationManager.permissionsHelper = permissions
        RadarSDKFraud.shared = fraudMock
        permissions.mockLocationServicesEnabled = true
        permissions.mockCoarseLocationPermissionGranted = false
        withoutPermission()

        locationClient.mockLocation = Location("RadarSDK").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis()
        }
        apiHelper.mockStatus = Radar.RadarStatus.SUCCESS
        val config = RadarTestUtils.jsonObjectFromResource("/get_config_response.json")
        apiHelper.queueMockResponses("v1/config", List(20) { config })
        Radar.setUserId("user-1")

        // The link lives in the verification manager, so each test gets a new one.
        previousVerificationManager = verificationManagerField().get(Radar)
        newVerificationManager()
    }

    @After
    fun tearDown() {
        Radar.stopTrackingVerified()
        verificationManagerField().set(Radar, previousVerificationManager)
        RadarSDKFraud.shared = originalFraud
    }

    @Test
    fun preciseStepUpSendsTheIpCheckIdOnce() {
        ipCheck(stepUp("ip-check-1"))

        withPermission()
        assertEquals("ip-check-1", preciseCheck().optString("previousCheckId"))
        assertFalse("the link is used once", preciseCheck().has("previousCheckId"))
    }

    @Test
    fun ipLevelWithPermissionIsAPreciseCheckAndSendsTheId() {
        ipCheck(stepUp("ip-check-1"))

        withPermission()
        val body = track(RadarVerificationLevel.IP)
        assertTrue(body.has("latitude"))
        assertEquals("ip-check-1", body.optString("previousCheckId"))
    }

    @Test
    fun ipResponseWithoutStepUpDoesNotLink() {
        ipCheck(response("ip-check-1"))

        withPermission()
        assertFalse(preciseCheck().has("previousCheckId"))
    }

    @Test
    fun ipRequestNeverSendsTheId() {
        ipCheck(stepUp("ip-check-1"))

        assertFalse(ipCheck(stepUp("ip-check-2")).has("previousCheckId"))
    }

    @Test
    fun secondIpCheckWithoutStepUpResetsTheLink() {
        ipCheck(stepUp("ip-check-1"))
        ipCheck(response("ip-check-2"))

        withPermission()
        assertFalse(preciseCheck().has("previousCheckId"))
    }

    @Test
    fun differentReasonDoesNotLinkAndEndsTheAttempt() {
        ipCheck(stepUp("ip-check-1"))

        withPermission()
        assertFalse(preciseCheck(reason = "withdraw").has("previousCheckId"))
        assertFalse("a new attempt started", preciseCheck().has("previousCheckId"))
    }

    @Test
    fun differentTransactionIdDoesNotLink() {
        ipCheck(stepUp("ip-check-1"))

        withPermission()
        assertFalse(preciseCheck(transactionId = "action-2").has("previousCheckId"))
    }

    @Test
    fun differentUserDoesNotLink() {
        ipCheck(stepUp("ip-check-1"))

        Radar.setUserId("user-2")
        withPermission()
        assertFalse(preciseCheck().has("previousCheckId"))
    }

    @Test
    fun linkBelongsToTheUserThatSentTheIpCheck() {
        apiHelper.onRequest = { path -> if (path == "v1/track") Radar.setUserId("user-2") }
        ipCheck(stepUp("ip-check-1"))
        apiHelper.onRequest = null

        Radar.setUserId("user-1")
        withPermission()
        assertEquals("ip-check-1", preciseCheck().optString("previousCheckId"))
    }

    @Test
    fun failedPreciseCheckKeepsTheLinkForTheRetry() {
        ipCheck(stepUp("ip-check-1"))

        val (status, _) = trackVerified(options(RadarVerificationLevel.PRECISE))
        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, status)

        withPermission()
        assertEquals("ip-check-1", preciseCheck().optString("previousCheckId"))
    }

    @Test
    fun getVerifiedLocationTokenDoesNotUseOrEndTheLink() {
        ipCheck(stepUp("ip-check-1"))

        withPermission()
        apiHelper.queueMockResponses("v1/track", listOf(response("precise-1")))
        val latch = CountDownLatch(1)
        Radar.getVerifiedLocationToken { _, _ -> latch.countDown() }
        await(latch)
        assertFalse(lastBody().has("previousCheckId"))

        assertEquals("ip-check-1", preciseCheck().optString("previousCheckId"))
    }

    @Test
    fun newVerificationManagerHasNoLink() {
        ipCheck(stepUp("ip-check-1"))

        newVerificationManager()
        withPermission()
        assertFalse(preciseCheck().has("previousCheckId"))
    }

    private fun verificationManagerField() = Radar::class.java.getDeclaredField("verificationManager").apply { isAccessible = true }

    private fun newVerificationManager() {
        verificationManagerField().set(
            Radar,
            RadarVerificationManager(context, Radar.logger, RadarRevealRiskManager(context, Radar.logger))
        )
    }

    private fun withPermission() {
        permissions.mockFineLocationPermissionGranted = true
    }

    private fun withoutPermission() {
        permissions.mockFineLocationPermissionGranted = false
    }

    /** A JWS track response with a token and the given check `_id`. */
    private fun response(id: String): JSONObject = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        .put("_id", id)
        .put("token", "verified-token")
        .put("expiresAt", "2030-01-01T00:00:00.000Z")
        .put("expiresIn", 90)
        .put("passed", false)

    private fun stepUp(id: String): JSONObject = response(id).put("requiredVerificationLevel", "precise")

    private fun options(
        level: RadarVerificationLevel,
        reason: String = "trade",
        transactionId: String = "action-1"
    ) = RadarTrackVerifiedOptions(reason = reason, transactionId = transactionId, verificationLevel = level)

    /** Runs an IP-only check (no permission) with the given response, and returns the request body. */
    private fun ipCheck(response: JSONObject): JSONObject {
        apiHelper.queueMockResponses("v1/track", listOf(response))
        val (status, token) = trackVerified(options(RadarVerificationLevel.IP))
        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertEquals(RadarVerificationLevel.IP, token?.verificationLevel)
        return lastBody().also {
            assertFalse(it.has("latitude"))
            assertEquals("ip", it.getString("verificationLevel"))
        }
    }

    private fun preciseCheck(reason: String = "trade", transactionId: String = "action-1"): JSONObject = track(RadarVerificationLevel.PRECISE, reason, transactionId)

    private fun track(
        level: RadarVerificationLevel,
        reason: String = "trade",
        transactionId: String = "action-1"
    ): JSONObject {
        apiHelper.queueMockResponses("v1/track", listOf(response("precise-check")))
        val (status, _) = trackVerified(options(level, reason, transactionId))
        assertEquals(Radar.RadarStatus.SUCCESS, status)
        return lastBody()
    }

    private fun trackVerified(
        options: RadarTrackVerifiedOptions
    ): Pair<Radar.RadarStatus?, RadarVerifiedLocationToken?> {
        val latch = CountDownLatch(1)
        var result: Pair<Radar.RadarStatus?, RadarVerifiedLocationToken?> = null to null
        Radar.trackVerified(options) { status, token ->
            result = status to token
            latch.countDown()
        }
        await(latch)
        return result
    }

    private fun await(latch: CountDownLatch) {
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(5, TimeUnit.SECONDS))
    }

    /** The plaintext body of the last verified track request, as the fraud SDK sealed it. */
    private fun lastBody(): JSONObject = JSONObject(fraudMock.lastHandle!!.sealOptions.single()["body"] as String)
}
