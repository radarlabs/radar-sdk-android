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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** trackVerified starts the Play Integrity warm-up before it asks for a location. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RadarTrackVerifiedWarmUpTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val apiHelper = RadarApiHelperMock()
    private val fraudMock = RadarSDKFraudMock()
    private val locationClient = RadarMockLocationProvider()
    private val permissions = RadarPermissionsHelperMock()
    private val originalFraud = RadarSDKFraud.shared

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
        permissions.mockFineLocationPermissionGranted = false

        locationClient.mockLocation = Location("RadarSDK").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis()
        }
        apiHelper.mockStatus = Radar.RadarStatus.SUCCESS
        val config = RadarTestUtils.jsonObjectFromResource("/get_config_response.json")!!
            .put("googleCloudProjectNumber", 123L)
        apiHelper.queueMockResponses("v1/config", List(5) { config })
        apiHelper.queueMockResponses("v1/track", List(5) { trackResponse() })
    }

    @After
    fun tearDown() {
        RadarSDKFraud.shared = originalFraud
    }

    @Test
    fun preciseCheckStartsTheWarmUpBeforeGettingALocation() {
        permissions.mockFineLocationPermissionGranted = true
        var locationRequestsAtWarmUp = -1
        fraudMock.onWarmUp = {
            locationRequestsAtWarmUp = locationClient.getCurrentLocationCount + locationClient.getLastLocationCount
        }

        assertEquals(Radar.RadarStatus.SUCCESS, trackVerified(RadarVerificationLevel.PRECISE))

        assertEquals(listOf<Long?>(123L), fraudMock.warmUpProjectNumbers)
        assertEquals("no location had been requested yet", 0, locationRequestsAtWarmUp)
        assertTrue(locationClient.getCurrentLocationCount + locationClient.getLastLocationCount > 0)
        assertEquals(1, fraudMock.prepareCount)
    }

    @Test
    fun ipOnlyCheckDoesNotWarmUp() {
        assertEquals(Radar.RadarStatus.SUCCESS, trackVerified(RadarVerificationLevel.IP))

        assertTrue(fraudMock.warmUpProjectNumbers.isEmpty())
        assertEquals(1, fraudMock.prepareCount)
    }

    private fun trackResponse() = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        .put("token", "verified-token")
        .put("expiresAt", "2030-01-01T00:00:00.000Z")
        .put("expiresIn", 90)
        .put("passed", true)

    private fun trackVerified(level: RadarVerificationLevel): Radar.RadarStatus? {
        val latch = CountDownLatch(1)
        var result: Radar.RadarStatus? = null
        Radar.trackVerified(RadarTrackVerifiedOptions(verificationLevel = level)) { status, _ ->
            result = status
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return result
    }
}
