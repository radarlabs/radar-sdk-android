package io.radar.sdk

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.net.ConnectivityManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.radar.sdk.RadarTrackingOptions.RadarTrackingOptionsSyncGeofences
import io.radar.sdk.helpers.RadarApiHelperMock
import io.radar.sdk.helpers.RadarFakeBeaconScanner
import io.radar.sdk.helpers.RadarMockLocationProvider
import io.radar.sdk.helpers.RadarPermissionsHelperMock
import io.radar.sdk.helpers.RadarSDKFraudMock
import io.radar.sdk.helpers.RadarTestUtils
import io.radar.sdk.model.RadarAddress
import io.radar.sdk.model.RadarAutocompleteEnrichedAddress
import io.radar.sdk.model.RadarBeacon
import io.radar.sdk.model.RadarChain
import io.radar.sdk.model.RadarConfig
import io.radar.sdk.model.RadarContext
import io.radar.sdk.model.RadarCoordinate
import io.radar.sdk.model.RadarEvent
import io.radar.sdk.model.RadarFraud
import io.radar.sdk.model.RadarGeofence
import io.radar.sdk.model.RadarInAppMessage
import io.radar.sdk.model.RadarPlace
import io.radar.sdk.model.RadarRegion
import io.radar.sdk.model.RadarRoute
import io.radar.sdk.model.RadarRoutes
import io.radar.sdk.model.RadarSdkConfiguration
import io.radar.sdk.model.RadarSegment
import io.radar.sdk.model.RadarTrip
import io.radar.sdk.model.RadarTripLeg
import io.radar.sdk.model.RadarUser
import io.radar.sdk.model.RadarVerificationLevel
import io.radar.sdk.model.RadarVerifiedLocationToken
import java.io.File
import java.time.Duration
import java.util.Calendar
import java.util.Date
import java.util.EnumSet
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSystemClock

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RadarTest {

    companion object {
        const val LATCH_TIMEOUT = 5L

        const val PUBLISHABLE_KEY = "prj_test_pk_0000000000000000000000000000000000000000"

        const val AUTOCOMPLETE_RESULT_ID = "v1_QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVphYmNkZWZnaGk"

        private val context: Context = ApplicationProvider.getApplicationContext()
        private val apiHelperMock = RadarApiHelperMock()
        private val fraudMock = RadarSDKFraudMock()
        private val originalFraud = RadarSDKFraud.shared
        private val locationClientMock = RadarMockLocationProvider()
        private val permissionsHelperMock = RadarPermissionsHelperMock()
    }

    private fun assertGeofencesOk(geofences: Array<RadarGeofence>?) {
        assertNotNull(geofences)
        geofences?.let {
            for (geofence in geofences) {
                assertGeofenceOk(geofence)
            }
        }
    }

    private fun assertGeofenceOk(geofence: RadarGeofence?) {
        assertNotNull(geofence)
        assertNotNull(geofence?.description)
        assertNotNull(geofence?.tag)
        assertNotNull(geofence?.externalId)
        assertNotNull(geofence?.metadata)
        assertNotNull(geofence?.geometry)
    }

    private fun assertChainsOk(chains: Array<RadarChain>?) {
        assertNotNull(chains)
        chains?.let {
            for (chain in chains) {
                assertChainOk(chain)
            }
        }
    }

    private fun assertChainOk(chain: RadarChain?) {
        assertNotNull(chain)
        assertNotNull(chain?.slug)
        assertNotNull(chain?.name)
        assertNotNull(chain?.externalId)
        assertNotNull(chain?.metadata)
    }

    /** Starts a session with no trace sampling decision yet. initialize() in setUp() decided the previous one. */
    private fun startNewSession() {
        val sessionId = RadarSettings.getSessionId(context).toLong() + 1
        context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE).edit().putLong("session_id", sessionId).commit()
    }

    private fun completedSpan(spanId: String) = RadarCompletedSpan(
        "span",
        "0123456789abcdef0123456789abcdef",
        spanId,
        null,
        RadarSpanKind.INTERNAL,
        1_780_000_000_000_000_000,
        1_780_000_000_100_000_000,
        Radar.RadarStatus.SUCCESS,
        emptyMap()
    )

    /** Uploads recorded spans and returns every span in the trace whose root is named [rootName]. */
    private fun uploadedTraceSpans(rootName: String): List<JSONObject> {
        Radar.traceManager!!.flushAndWaitForTesting()
        val spans = apiHelperMock.capturedTraceSpans()
        val traceId = spans.single { it.getString("name") == rootName }.getString("traceId")
        return spans.filter { it.getString("traceId") == traceId }
    }

    private fun uploadedTrace(rootName: String): Map<String, JSONObject> = uploadedTraceSpans(rootName).associateBy { it.getString("name") }

    private fun traceAttribute(span: JSONObject, key: String): JSONObject? {
        val attributes = span.getJSONArray("attributes")
        return (0 until attributes.length()).map { attributes.getJSONObject(it) }.firstOrNull { it.getString("key") == key }?.getJSONObject("value")
    }

    private fun mockTrackOnceLocation(): Location {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val location = Location("RadarSDK").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis()
        }
        locationClientMock.mockLocation = location
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")
        return location
    }

    private fun trackOnceAndWait(beacons: Boolean) {
        val latch = CountDownLatch(1)
        Radar.trackOnce(RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.MEDIUM, beacons) { _, _, _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))
    }

    private fun assertPlacesOk(places: Array<RadarPlace>?) {
        assertNotNull(places)
        places?.let {
            for (place in places) {
                assertPlaceOk(place)
            }
        }
    }

    private fun assertPlaceOk(place: RadarPlace?) {
        assertNotNull(place)
        assertNotNull(place?._id)
        assertNotNull(place?.categories)
        place?.categories?.let {
            assertTrue(place.categories.count() > 0)
        }
        place?.chain?.let {
            assertChainOk(place.chain)
        }
        assertNotNull(place?.location)
    }

    private fun assertRegionOk(region: RadarRegion?) {
        assertNotNull(region)
        assertNotNull(region?._id)
        assertNotNull(region?.name)
        assertNotNull(region?.code)
        assertNotNull(region?.type)
    }

    private fun assertSegmentsOk(segments: Array<RadarSegment>?) {
        assertNotNull(segments)
        segments?.let {
            for (segment in segments) {
                assertSegmentOk(segment)
            }
        }
    }

    private fun assertSegmentOk(segment: RadarSegment?) {
        assertNotNull(segment)
        assertNotNull(segment?.description)
        assertNotNull(segment?.externalId)
    }

    private fun assertTripOk(trip: RadarTrip?) {
        assertNotNull(trip)
        assertNotNull(trip?.externalId)
        assertNotNull(trip?.metadata)
        assertNotNull(trip?.destinationGeofenceTag)
        assertNotNull(trip?.destinationGeofenceExternalId)
        assertNotNull(trip?.destinationLocation)
        assertNotNull(trip?.mode)
        assertNotNull(trip?.etaDistance)
        assertNotEquals(trip?.etaDistance, 0)
        assertNotNull(trip?.etaDuration)
        assertNotEquals(trip?.etaDuration, 0)
        assertEquals(trip?.status, RadarTrip.RadarTripStatus.STARTED)
    }

    private fun assertFraudOk(fraud: RadarFraud?) {
        assertNotNull(fraud)
        assertTrue(fraud!!.proxy)
        assertTrue(fraud.mocked)
        assertTrue(fraud.compromised)
        assertTrue(fraud.jumped)
    }

    private fun assertUserOk(user: RadarUser?) {
        assertNotNull(user)
        assertNotNull(user?._id)
        assertNotNull(user?.userId)
        assertNotNull(user?.deviceId)
        assertNotNull(user?.description)
        assertNotNull(user?.metadata)
        assertNotNull(user?.location)
        assertGeofencesOk(user?.geofences)
        assertPlaceOk(user?.place)
        assertRegionOk(user?.country)
        assertRegionOk(user?.state)
        assertRegionOk(user?.dma)
        assertRegionOk(user?.postalCode)
        assertChainsOk(user?.nearbyPlaceChains)
        assertSegmentsOk(user?.segments)
        assertChainsOk(user?.topChains)
        assertNotEquals(user?.source, Radar.RadarLocationSource.UNKNOWN)
        assertTripOk(user?.trip)
        assertFraudOk(user?.fraud)
    }

    private fun assertEventsOk(events: Array<RadarEvent>?) {
        assertNotNull(events)
        events?.let {
            for (event in events) {
                assertEventOk(event)
            }
        }
    }

    private fun assertEventOk(event: RadarEvent?) {
        assertNotNull(event)
        assertNotNull(event?._id)
        assertNotNull(event?.createdAt)
        assertNotNull(event?.actualCreatedAt)
        assertNotEquals(event?.type, RadarEvent.RadarEventType.UNKNOWN)
        assertNotEquals(event?.confidence, RadarEvent.RadarEventConfidence.NONE)
        assertNotNull(event?.location)
        if (event?.type == RadarEvent.RadarEventType.USER_ENTERED_GEOFENCE) {
            assertGeofenceOk(event.geofence)
        } else if (event?.type == RadarEvent.RadarEventType.USER_EXITED_GEOFENCE) {
            assertGeofenceOk(event.geofence)
            assertTrue(event.duration > 0)
        } else if (event?.type == RadarEvent.RadarEventType.USER_ENTERED_PLACE) {
            assertPlaceOk(event.place)
        } else if (event?.type == RadarEvent.RadarEventType.USER_EXITED_PLACE) {
            assertPlaceOk(event.place)
            assertTrue(event.duration > 0)
        } else if (event?.type == RadarEvent.RadarEventType.USER_NEARBY_PLACE_CHAIN) {
            assertPlaceOk(event.place)
        } else if (event?.type == RadarEvent.RadarEventType.USER_ENTERED_REGION_COUNTRY) {
            assertRegionOk(event.region)
        } else if (event?.type == RadarEvent.RadarEventType.USER_EXITED_REGION_COUNTRY) {
            assertRegionOk(event.region)
        } else if (event?.type == RadarEvent.RadarEventType.USER_ENTERED_REGION_STATE) {
            assertRegionOk(event.region)
        } else if (event?.type == RadarEvent.RadarEventType.USER_EXITED_REGION_STATE) {
            assertRegionOk(event.region)
        } else if (event?.type == RadarEvent.RadarEventType.USER_ENTERED_REGION_DMA) {
            assertRegionOk(event.region)
        } else if (event?.type == RadarEvent.RadarEventType.USER_EXITED_REGION_DMA) {
            assertRegionOk(event.region)
        }
    }

    private fun assertAddressesOk(addresses: Array<RadarAddress>?) {
        assertNotNull(addresses)
        addresses?.let {
            for (address in addresses) {
                assertAddressOk(address)
            }
        }
    }

    private fun assertAddressOk(address: RadarAddress?) {
        assertNotNull(address)
        assertNotEquals(address?.coordinate?.latitude, 0)
        assertNotEquals(address?.coordinate?.longitude, 0)
        assertNotNull(address?.formattedAddress)
        assertNotNull(address?.country)
        assertNotNull(address?.countryCode)
        assertNotNull(address?.countryFlag)
        assertNotNull(address?.state)
        assertNotNull(address?.stateCode)
        assertNotNull(address?.postalCode)
        assertNotNull(address?.city)
        assertNotNull(address?.borough)
        assertNotNull(address?.county)
        assertNotNull(address?.neighborhood)
        assertNotNull(address?.street)
        assertNotNull(address?.number)
        assertNotEquals(address?.confidence, RadarAddress.RadarAddressConfidence.NONE)
    }

    private fun sessionTokenFromPath(path: String?): String? = path?.let { Regex("sessionToken=([^&]+)").find(it)?.groupValues?.get(1) }

    /**
     * Runs an autocomplete request through a session and returns the addresses it produced.
     */
    private fun autocompleteAddresses(session: RadarAutocompleteSession, query: String = "brooklyn roasting"): Array<RadarAddress>? {
        val latch = CountDownLatch(1)
        var addresses: Array<RadarAddress>? = null

        session.autocomplete(query, limit = 10) { _, callbackAddresses ->
            addresses = callbackAddresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        return addresses
    }

    /**
     * Reports a selection through a session and returns the status it completed with.
     */
    private fun select(session: RadarAutocompleteSession, address: RadarAddress): Pair<Radar.RadarStatus?, RadarAutocompleteEnrichedAddress?> {
        val latch = CountDownLatch(1)
        var status: Radar.RadarStatus? = null
        var selected: RadarAutocompleteEnrichedAddress? = null

        session.select(address) { callbackStatus, callbackAddress ->
            status = callbackStatus
            selected = callbackAddress
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        return Pair(status, selected)
    }

    private fun assertContextOk(context: RadarContext?) {
        assertNotNull(context)
        assertGeofencesOk(context?.geofences)
        assertPlaceOk(context?.place)
        assertRegionOk(context?.country)
        assertRegionOk(context?.state)
        assertRegionOk(context?.dma)
        assertRegionOk(context?.postalCode)
    }

    private fun assertRoutesOk(routes: RadarRoutes?) {
        assertNotNull(routes)
        assertNotNull(routes?.geodesic)
        assertNotNull(routes?.geodesic?.distance?.text)
        assertNotEquals(routes?.geodesic?.distance?.value, 0)
        assertRouteOk(routes?.foot)
        assertRouteOk(routes?.bike)
        assertRouteOk(routes?.car)
    }

    private fun assertRouteOk(route: RadarRoute?) {
        assertNotNull(route)
        assertNotNull(route?.distance?.text)
        assertNotEquals(route?.distance?.value, 0)
        assertNotNull(route?.duration?.text)
        assertNotEquals(route?.duration?.value, 0)
    }

    private class RecordingReceiver : RadarReceiver() {
        var error: Radar.RadarStatus? = null
        val logs = mutableListOf<String>()

        override fun onEventsReceived(
            context: Context,
            events: Array<RadarEvent>,
            user: RadarUser?
        ) {}

        override fun onLocationUpdated(
            context: Context,
            location: Location,
            user: RadarUser
        ) {}

        override fun onClientLocationUpdated(
            context: Context,
            location: Location,
            stopped: Boolean,
            source: Radar.RadarLocationSource
        ) {}

        override fun onError(
            context: Context,
            status: Radar.RadarStatus
        ) {
            error = status
        }

        override fun onLog(context: Context, message: String) {
            logs += message
        }
    }

    private class RecordingVerifiedReceiver : RadarVerifiedReceiver() {
        var ipChanged = false

        override fun onTokenUpdated(
            context: Context,
            token: RadarVerifiedLocationToken
        ) {}

        override fun onIpChanged(context: Context) {
            ipChanged = true
        }
    }

    private class BlockingLogApiHelper(
        private val entered: CountDownLatch,
        private val release: CountDownLatch,
        private val uploadCount: AtomicInteger
    ) : RadarApiHelper() {
        override fun request(
            context: Context,
            method: String,
            path: String,
            headers: Map<String, String>?,
            params: JSONObject?,
            sleep: Boolean,
            callback: RadarApiHelper.RadarApiCallback?,
            extendedTimeout: Boolean,
            stream: Boolean,
            logPayload: Boolean,
            verified: Boolean,
            imageCallback: RadarApiHelper.RadarImageApiCallback?,
            verifiedHostOverride: String?,
            prepareRequest: (() -> JSONObject)?,
            preparationFailureHandler: ((Exception) -> Unit)?,
            queue: RadarRequestQueue,
            traceSpan: RadarTraceSpan?
        ) {
            if (path == "v1/logs") {
                uploadCount.incrementAndGet()
                entered.countDown()
                release.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
            }
            callback?.onComplete(Radar.RadarStatus.SUCCESS)
        }
    }

    @Before
    fun setUp() {
        context.applicationInfo.processName = context.packageName
        Radar.logger = RadarLogger(context)
        Radar.apiClient = RadarApiClient(context, Radar.logger)
        Radar.apiClient.apiHelper = apiHelperMock
        setUpLogConversionTest()
        // PackageManager state resets between tests but preferences don't, so drop the saved boot receiver state
        context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE).edit().remove("boot_receiver_enabled").commit()
        // initialize() only creates the trace manager once, so reset it to pick up this test's apiClient.
        Radar.traceManager?.shutdownForTesting()
        Radar.traceManager = null

        declareForegroundService()
        Radar.initialize(context, PUBLISHABLE_KEY)

        Radar.locationManager.locationClient = locationClientMock
        Radar.locationManager.permissionsHelper = permissionsHelperMock
        RadarSDKFraud.shared = fraudMock
        permissionsHelperMock.mockCoarseLocationPermissionGranted = false
        permissionsHelperMock.mockLocationServicesEnabled = true

        // Clear any existing tags to ensure clean state
        RadarSettings.removeTags(context, arrayOf("premium", "beta_user", "vip", "test_tag_1", "test_tag_2", "nonexistent_tag"))

        // Clear captured parameters from previous tests
        apiHelperMock.clearCapturedParams()
        apiHelperMock.mockResponses.clear()
        apiHelperMock.mockResponseQueues.clear()
        apiHelperMock.mockStatusQueues.clear()
        Radar.flushBatch()
    }

    @After
    fun tearDown() {
        RadarSDKFraud.shared = originalFraud
        apiHelperMock.mockResponseQueues.clear()
    }

    @Test
    fun test_Radar_initialize() {
        assertEquals(PUBLISHABLE_KEY, RadarSettings.getPublishableKey(context))
    }

    @Test
    fun persistedTripAndPreviousProcessMarkerEmitTerminationOnceOnForeground() {
        val receiver = RecordingReceiver()
        Radar.setReceiver(receiver)
        RadarSettings.setLogLevel(context, Radar.RadarLogLevel.DEBUG)
        RadarSettings.setTripOptions(context, RadarTripOptions("foreground-trip"))
        setLifecycleMarkerForTest(previousProcessMarker = true)
        setRadarPrivateField("pendingUncleanPreviousProcessWithActiveTrip", false)
        setRadarPrivateField("didEvaluateForegroundProcess", false)
        setActivityForegroundForTest(false)

        try {
            Radar.initialize(context, PUBLISHABLE_KEY)

            assertTrue(receiver.logs.none { it == RadarLifecycleMarker.APP_TERMINATING_MESSAGE })
            assertTrue(getRadarPrivateBoolean("pendingUncleanPreviousProcessWithActiveTrip"))

            setActivityForegroundForTest(true)
            RadarSettings.setLogLevel(context, Radar.RadarLogLevel.DEBUG)
            setRadarPrivateField("didEvaluateForegroundProcess", false)
            Radar.handleForegroundProcessStart()
            Radar.handleForegroundProcessStart()

            assertEquals(1, receiver.logs.count { it == RadarLifecycleMarker.APP_TERMINATING_MESSAGE })
        } finally {
            Radar.setReceiver(null)
            RadarSettings.setTripOptions(context, null)
            setActivityForegroundForTest(true)
        }
    }

    @Test
    fun tripStartedAfterInitializationDoesNotEmitTerminationFallback() {
        val receiver = RecordingReceiver()
        Radar.setReceiver(receiver)
        RadarSettings.setLogLevel(context, Radar.RadarLogLevel.DEBUG)
        RadarSettings.setTripOptions(context, null)
        setLifecycleMarkerForTest(previousProcessMarker = true)
        setRadarPrivateField("pendingUncleanPreviousProcessWithActiveTrip", false)
        setRadarPrivateField("didEvaluateForegroundProcess", false)
        setActivityForegroundForTest(false)

        try {
            Radar.initialize(context, PUBLISHABLE_KEY)
            RadarSettings.setTripOptions(context, RadarTripOptions("later-trip"))
            setActivityForegroundForTest(true)
            Radar.handleForegroundProcessStart()

            assertTrue(receiver.logs.none { it == RadarLifecycleMarker.APP_TERMINATING_MESSAGE })
        } finally {
            Radar.setReceiver(null)
            RadarSettings.setTripOptions(context, null)
            setActivityForegroundForTest(true)
        }
    }

    @Test
    fun secondaryProcessDoesNotOwnLifecycleMarker() {
        val preferences = context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE)
        preferences.edit().remove("app_lifecycle_marker").commit()
        setRadarPrivateField("lifecycleMarker", RadarLifecycleMarker(preferences))
        context.applicationInfo.processName = "${context.packageName}:secondary"

        try {
            Radar.initialize(context, PUBLISHABLE_KEY)

            assertFalse(preferences.getBoolean("app_lifecycle_marker", false))
        } finally {
            context.applicationInfo.processName = context.packageName
        }
    }

    @Test
    fun concurrentLogFlushUploadsOnlyOneSnapshot() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val uploadCount = AtomicInteger()
        val receiver = RecordingReceiver()
        Radar.setReceiver(receiver)
        Radar.apiClient = RadarApiClient(
            context,
            Radar.logger,
            BlockingLogApiHelper(entered, release, uploadCount)
        )
        Radar.initialized = true
        Radar.sendLog(Radar.RadarLogLevel.DEBUG, "concurrent flush", null)

        val firstFlush = Thread { Radar.flushLogs() }
        firstFlush.start()
        assertTrue(entered.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

        Radar.flushLogs()
        release.countDown()
        firstFlush.join(TimeUnit.SECONDS.toMillis(LATCH_TIMEOUT))

        assertEquals(1, uploadCount.get())
        Radar.setReceiver(null)
    }

    @Test
    fun livePublishableKeyFlushesLogs() {
        val previousApiClient = Radar.apiClient
        val uploadCount = AtomicInteger()
        Radar.apiClient = RadarApiClient(
            context,
            Radar.logger,
            BlockingLogApiHelper(CountDownLatch(1), CountDownLatch(0), uploadCount)
        )
        RadarSettings.setPublishableKey(context, "prj_live_pk_0000000000000000000000000000000000000000")
        Radar.initialized = true
        Radar.sendLog(Radar.RadarLogLevel.DEBUG, "live key flush", null)

        try {
            Radar.flushLogs()

            assertEquals(1, uploadCount.get())
        } finally {
            Radar.apiClient = previousApiClient
            RadarSettings.setPublishableKey(context, PUBLISHABLE_KEY)
        }
    }

    private fun setRadarPrivateField(name: String, value: Any) {
        Radar::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(Radar, value)
        }
    }

    private fun getRadarPrivateBoolean(name: String): Boolean = Radar::class.java.getDeclaredField(name).run {
        isAccessible = true
        getBoolean(Radar)
    }

    private fun setLifecycleMarkerForTest(previousProcessMarker: Boolean) {
        val preferences = context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE)
        preferences.edit().putBoolean("app_lifecycle_marker", previousProcessMarker).commit()
        setRadarPrivateField("lifecycleMarker", RadarLifecycleMarker(preferences))
    }

    private fun setActivityForegroundForTest(value: Boolean) {
        RadarActivityLifecycleCallbacks::class.java.getDeclaredField("foreground").apply {
            isAccessible = true
            setBoolean(null, value)
        }
    }

    @Test
    fun test_Radar_setReceiver_beforeInitialize() {
        val receiver = RecordingReceiver()
        Radar.initialized = false

        try {
            Radar.setReceiver(receiver)

            assertNull(receiver.error)

            Radar.initialize(context, PUBLISHABLE_KEY)
            Radar.sendError(Radar.RadarStatus.ERROR_UNKNOWN)

            assertEquals(Radar.RadarStatus.ERROR_UNKNOWN, receiver.error)
        } finally {
            Radar.setReceiver(null)
        }
    }

    @Test
    fun test_Radar_initialize_receiverOverridesPreinitializedReceiver() {
        val preinitializedReceiver = RecordingReceiver()
        val initializationReceiver = RecordingReceiver()
        Radar.initialized = false

        try {
            Radar.setReceiver(preinitializedReceiver)

            Radar.initialize(
                context,
                PUBLISHABLE_KEY,
                RadarInitializeOptions(
                    radarReceiver = initializationReceiver
                )
            )
            Radar.sendError(Radar.RadarStatus.ERROR_UNKNOWN)

            assertNull(preinitializedReceiver.error)
            assertEquals(
                Radar.RadarStatus.ERROR_UNKNOWN,
                initializationReceiver.error
            )
        } finally {
            Radar.setReceiver(null)
        }
    }

    @Test
    fun test_Radar_setReceiver_nullBeforeInitialize() {
        val receiver = RecordingReceiver()
        Radar.initialized = false

        try {
            Radar.setReceiver(receiver)
            Radar.setReceiver(null)

            Radar.initialize(context, PUBLISHABLE_KEY)
            Radar.sendError(Radar.RadarStatus.ERROR_UNKNOWN)

            assertNull(receiver.error)
        } finally {
            Radar.setReceiver(null)
        }
    }

    @Test
    fun test_Radar_setVerifiedReceiver_beforeInitialize() {
        val receiver = RecordingVerifiedReceiver()
        val connectivityManager =
            context.getSystemService(
                Context.CONNECTIVITY_SERVICE
            ) as ConnectivityManager
        val shadowConnectivityManager = shadowOf(connectivityManager)
        val initialCallbackCount =
            shadowConnectivityManager.networkCallbacks.size

        Radar.initialized = false

        try {
            Radar.setVerifiedReceiver(receiver)

            assertTrue(Radar.hasVerifiedReceiver())
            assertFalse(receiver.ipChanged)
            assertEquals(
                initialCallbackCount,
                shadowConnectivityManager.networkCallbacks.size
            )

            Radar.initialize(context, PUBLISHABLE_KEY)

            assertEquals(
                initialCallbackCount + 1,
                shadowConnectivityManager.networkCallbacks.size
            )

            Radar.sendIpChanged()
            assertTrue(receiver.ipChanged)
        } finally {
            Radar.setVerifiedReceiver(null)
        }
        assertEquals(
            initialCallbackCount,
            shadowConnectivityManager.networkCallbacks.size
        )
    }

    @Test
    fun test_Radar_setVerifiedReceiver_nullBeforeInitialize() {
        val receiver = RecordingVerifiedReceiver()
        Radar.initialized = false

        try {
            Radar.setVerifiedReceiver(receiver)
            Radar.setVerifiedReceiver(null)

            assertFalse(Radar.hasVerifiedReceiver())

            Radar.initialize(context, PUBLISHABLE_KEY)
            Radar.sendIpChanged()

            assertFalse(receiver.ipChanged)
        } finally {
            Radar.setVerifiedReceiver(null)
        }
    }

    @Test
    fun test_Radar_setUserId() {
        val userId = "userId"
        Radar.setUserId(userId)
        assertEquals(userId, Radar.getUserId())
    }

    @Test
    fun test_Radar_setUserId_null() {
        Radar.setUserId(null)
        assertNull(Radar.getUserId())
    }

    @Test
    fun test_Radar_setDescription() {
        val description = "description"
        Radar.setDescription(description)
        assertEquals(description, Radar.getDescription())
    }

    @Test
    fun test_Radar_setDescription_null() {
        Radar.setDescription(null)
        assertNull(Radar.getDescription())
    }

    @Test
    fun test_Radar_setMetadata() {
        val metadata = JSONObject(mapOf("foo" to "bar", "baz" to true, "qux" to 1))
        Radar.setMetadata(metadata)
        assertEquals(metadata.toString(), Radar.getMetadata()?.toString())
    }

    @Test
    fun test_Radar_setNotificationsOptions() {
        val notificationOptions = RadarNotificationOptions(
            "foo",
            "red",
            "bar",
            "blue",
            "hello",
            "white"
        )
        Radar.setNotificationOptions(notificationOptions)
        assertEquals(notificationOptions, RadarSettings.getNotificationOptions(context))
    }

    @Test
    fun test_Radar_notificationSettingDefaults() {
        Radar.setForegroundServiceOptions(
            RadarTrackingOptions.RadarTrackingOptionsForegroundService(
                text = "Text",
                title = "Title",
                icon = 1337,
                updatesOnly = true
            )
        )
        // Radar.setNotificationOptions has side effects on foregroundServiceOptions.
        Radar.setNotificationOptions(
            RadarNotificationOptions(
                "foo",
                "red",
                "bar",
                "blue",
                "hello",
                "white"
            )
        )
        assertEquals("bar", RadarSettings.getForegroundService(context).iconString)
        assertEquals("blue", RadarSettings.getForegroundService(context).iconColor)
        // We do not clear existing values of iconString and iconColor with null values.
        Radar.setForegroundServiceOptions(
            RadarTrackingOptions.RadarTrackingOptionsForegroundService(
                text = "Text",
                title = "Title",
                icon = 1337,
                updatesOnly = true
            )
        )
        assertEquals("bar", RadarSettings.getForegroundService(context).iconString)
        assertEquals("blue", RadarSettings.getForegroundService(context).iconColor)
        Radar.setForegroundServiceOptions(
            RadarTrackingOptions.RadarTrackingOptionsForegroundService(
                text = "Text",
                title = "Title",
                iconString = "test",
                iconColor = "red",
                icon = 1337,
                updatesOnly = true
            )
        )
        assertEquals("test", RadarSettings.getForegroundService(context).iconString)
        assertEquals("red", RadarSettings.getForegroundService(context).iconColor)
    }

    @Test
    fun test_Radar_setMetadata_null() {
        Radar.setMetadata(null)
        assertNull(Radar.getMetadata())
    }

    @Test
    fun test_Radar_addTags() {
        val tags = arrayOf("premium", "beta_user")
        Radar.addTags(tags)

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(2, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("premium"))
        assertTrue(retrievedTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(tags)
    }

    @Test
    fun test_Radar_removeTags() {
        // Add tags first
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Remove some tags
        Radar.removeTags(arrayOf("beta_user"))

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(1, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("premium"))
        assertFalse(retrievedTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium"))
    }

    @Test
    fun test_Radar_getTags_initial() {
        // Clear any existing tags
        Radar.removeTags(arrayOf("premium", "beta_user"))

        // Initially should be null
        assertNull(Radar.getTags())
    }

    @Test
    fun test_Radar_addTags_duplicates() {
        // Add tags first time
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Add same tags again (should not create duplicates)
        Radar.addTags(arrayOf("premium", "beta_user"))

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(2, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("premium"))
        assertTrue(retrievedTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_Radar_addTags_additional() {
        // Add initial tags
        Radar.addTags(arrayOf("premium"))

        // Add additional tags
        Radar.addTags(arrayOf("beta_user", "vip"))

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(3, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("premium"))
        assertTrue(retrievedTags.contains("beta_user"))
        assertTrue(retrievedTags.contains("vip"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user", "vip"))
    }

    @Test
    fun test_Radar_removeTags_all() {
        // Add tags first
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Remove all tags
        Radar.removeTags(arrayOf("premium", "beta_user"))

        val retrievedTags = Radar.getTags()
        assertNull(retrievedTags)

        // No cleanup needed since all tags were removed
    }

    @Test
    fun test_Radar_removeTags_nonexistent() {
        // Add some tags
        Radar.addTags(arrayOf("premium"))

        // Try to remove tags that don't exist
        Radar.removeTags(arrayOf("nonexistent_tag"))

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(1, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("premium"))

        // Clean up
        Radar.removeTags(arrayOf("premium"))
    }

    @Test
    fun test_Radar_tags_persistence() {
        // Add tags
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Verify they are stored
        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(2, retrievedTags!!.size)

        // Verify they are stored in RadarSettings directly
        val settingsTags = RadarSettings.getTags(context)
        assertNotNull(settingsTags)
        assertEquals(2, settingsTags!!.size)
        assertTrue(settingsTags.contains("premium"))
        assertTrue(settingsTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    private fun trackOnceAndCaptureParams(notificationsEnabled: Boolean): JSONObject? {
        shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .setNotificationsEnabled(notificationsEnabled)
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")
        apiHelperMock.clearCapturedParams()

        val latch = CountDownLatch(1)
        Radar.trackOnce { _, _, _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals("v1/track", apiHelperMock.lastCapturedPath)
        return apiHelperMock.lastCapturedParams
    }

    @Test
    fun test_Radar_track_sendsNotificationAuthorization_whenNotificationsEnabled() {
        val params = trackOnceAndCaptureParams(notificationsEnabled = true)
        assertTrue(params!!.has("notificationAuthorization"))
        assertTrue(params.getBoolean("notificationAuthorization"))
    }

    @Test
    fun test_Radar_track_sendsNotificationAuthorization_whenNotificationsDisabled() {
        val params = trackOnceAndCaptureParams(notificationsEnabled = false)
        assertTrue(params!!.has("notificationAuthorization"))
        assertFalse(params.getBoolean("notificationAuthorization"))
    }

    private fun notificationManagerWithChannels(vararg channels: Pair<String, Int>): NotificationManager {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(notificationManager).setNotificationsEnabled(true)
        notificationManager.notificationChannels.forEach { notificationManager.deleteNotificationChannel(it.id) }
        channels.forEach { (id, importance) ->
            notificationManager.createNotificationChannel(NotificationChannel(id, id, importance))
        }
        return notificationManager
    }

    @Test
    fun test_RadarUtils_notificationAuthorization_falseWhenEveryAppChannelBlocked() {
        notificationManagerWithChannels(
            "marketing" to NotificationManager.IMPORTANCE_NONE,
            "transactional" to NotificationManager.IMPORTANCE_NONE
        )
        assertFalse(RadarUtils.getNotificationAuthorization(context))
    }

    @Test
    fun test_RadarUtils_notificationAuthorization_trueWhenAnyAppChannelOpen() {
        notificationManagerWithChannels(
            "marketing" to NotificationManager.IMPORTANCE_NONE,
            "transactional" to NotificationManager.IMPORTANCE_DEFAULT
        )
        assertTrue(RadarUtils.getNotificationAuthorization(context))
    }

    @Test
    fun test_RadarUtils_notificationAuthorization_ignoresForegroundServiceChannel() {
        notificationManagerWithChannels(
            RadarForegroundService.CHANNEL_ID to NotificationManager.IMPORTANCE_LOW,
            "marketing" to NotificationManager.IMPORTANCE_NONE
        )
        assertFalse(RadarUtils.getNotificationAuthorization(context))
    }

    @Test
    fun test_Radar_getConfig_sendsNotificationAuthorization() {
        shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .setNotificationsEnabled(false)
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.clearCapturedParams()

        Radar.apiClient.getConfig("resume")
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val configPath = apiHelperMock.capturedPaths.firstOrNull { it.startsWith("v1/config") }
        assertNotNull(configPath)
        assertTrue(configPath!!.contains("&notificationAuthorization=false"))
    }

    @Test
    fun test_Radar_tags_included_in_track_request() {
        // Set up location permissions and mock location
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        // Set up mock response
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        // Add user tags
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Clear captured parameters
        apiHelperMock.clearCapturedParams()

        // Perform track request
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        // Verify the request was successful
        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Verify the track request was made
        assertEquals("POST", apiHelperMock.lastCapturedMethod)
        assertEquals("v1/track", apiHelperMock.lastCapturedPath)

        // Verify user tags were included in the request
        val capturedParams = apiHelperMock.lastCapturedParams
        assertNotNull(capturedParams)

        val userTagsArray = capturedParams!!.optJSONArray("userTags")
        assertNotNull(userTagsArray)
        assertEquals(2, userTagsArray!!.length())

        val userTagsList = mutableListOf<String>()
        for (i in 0 until userTagsArray.length()) {
            userTagsList.add(userTagsArray.getString(i))
        }

        assertTrue(userTagsList.contains("premium"))
        assertTrue(userTagsList.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_Radar_tags_not_included_when_empty() {
        // Set up location permissions and mock location
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        // Set up mock response
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        // Ensure no user tags are set
        Radar.removeTags(arrayOf("premium", "beta_user"))

        // Clear captured parameters
        apiHelperMock.clearCapturedParams()

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        // Verify the request was successful
        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Verify the track request was made
        assertEquals("POST", apiHelperMock.lastCapturedMethod)
        assertEquals("v1/track", apiHelperMock.lastCapturedPath)

        // Verify user tags were included in the request
        val capturedParams = apiHelperMock.lastCapturedParams
        assertNotNull(capturedParams)

        val userTagsArray = capturedParams!!.optJSONArray("userTags")
        assertNull(userTagsArray)
    }

    @Test
    fun test_Radar_tags_sync_after_set() {
        // Set up location permissions and mock location
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        // Set up mock response
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        // Add user tags
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Clear captured parameters
        apiHelperMock.clearCapturedParams()

        // Verify that a track request was made due to syncAfterSetUser
        Radar.trackOnce { status, _, _, _ ->
            assertEquals(Radar.RadarStatus.SUCCESS, status)
        }
        // We can verify this by checking if the last captured path is "v1/track"
        // Note: This test assumes syncAfterSetUser is enabled in the test configuration
        val capturedPath = apiHelperMock.lastCapturedPath
        // Assert that the track request was made
        assertEquals("v1/track", capturedPath)

        // Verify that user tags were included in the sync request
        val capturedParams = apiHelperMock.lastCapturedParams
        assertNotNull(capturedParams)

        val userTagsArray = capturedParams!!.optJSONArray("userTags")
        assertNotNull(userTagsArray)
        assertEquals(2, userTagsArray!!.length())
        assertTrue(userTagsArray.toString().contains("premium"))
        assertTrue(userTagsArray.toString().contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_Radar_userTags_manual_track() {
        // Set up mock response
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        // Add user tags
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Clear captured parameters
        apiHelperMock.clearCapturedParams()

        // Create a manual location
        val manualLocation = Location("RadarSDK")
        manualLocation.latitude = 40.78382
        manualLocation.longitude = -73.97536
        manualLocation.accuracy = 65f
        manualLocation.time = System.currentTimeMillis()

        // Perform manual track
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce(manualLocation) { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        // Verify the request was successful
        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Verify user tags were included in the request
        val capturedParams = apiHelperMock.lastCapturedParams
        assertNotNull(capturedParams)

        val userTagsArray = capturedParams!!.optJSONArray("userTags")
        assertNotNull(userTagsArray)
        assertEquals(2, userTagsArray!!.length())

        val userTagsList = mutableListOf<String>()
        for (i in 0 until userTagsArray.length()) {
            userTagsList.add(userTagsArray.getString(i))
        }

        assertTrue(userTagsList.contains("premium"))
        assertTrue(userTagsList.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_Radar_altitudeAdjustments_included_in_track_request() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        val adjustments = JSONArray()
        adjustments.put(JSONObject().put("geofenceId", "abc123").put("altitude", 100.5).put("confidence", 3))
        adjustments.put(JSONObject().put("geofenceId", "def456").put("altitude", 200.0).put("confidence", 2))
        RadarState.setAltitudeAdjustments(context, adjustments)

        apiHelperMock.clearCapturedParams()

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        assertEquals("POST", apiHelperMock.lastCapturedMethod)
        assertEquals("v1/track", apiHelperMock.lastCapturedPath)

        val capturedParams = apiHelperMock.lastCapturedParams
        assertNotNull(capturedParams)

        val apiAdjustments = capturedParams!!.optJSONArray("altitudeAdjustments")
        assertNotNull(apiAdjustments)
        assertEquals(2, apiAdjustments!!.length())
        assertEquals("abc123", apiAdjustments.getJSONObject(0).getString("geofenceId"))
        assertEquals("def456", apiAdjustments.getJSONObject(1).getString("geofenceId"))

        RadarState.setAltitudeAdjustments(context, null)
    }

    @Test
    fun test_Radar_altitudeAdjustments_persistence() {
        val adjustments = JSONArray()
        val adj1 = JSONObject().put("altitude", 100.0).put("adjustment", 5.0)
        val adj2 = JSONObject().put("altitude", 200.0).put("adjustment", -3.0)
        adjustments.put(adj1)
        adjustments.put(adj2)

        RadarState.setAltitudeAdjustments(context, adjustments)

        val retrieved = RadarState.getAltitudeAdjustments(context)
        assertNotNull(retrieved)
        assertEquals(2, retrieved!!.length())
        RadarState.setAltitudeAdjustments(context, null)
    }

    @Test
    fun test_Radar_altitudeAdjustments_cleared_when_null() {
        val adjustments = JSONArray().put(JSONObject().put("altitude", 100.0))
        RadarState.setAltitudeAdjustments(context, adjustments)
        assertNotNull(RadarState.getAltitudeAdjustments(context))

        RadarState.setAltitudeAdjustments(context, null)
        assertNull(RadarState.getAltitudeAdjustments(context))
    }

    @Test
    fun test_Radar_altitudeAdjustments_cleared_when_empty() {
        val adjustments = JSONArray().put(JSONObject().put("altitude", 100.0))
        RadarState.setAltitudeAdjustments(context, adjustments)

        RadarState.setAltitudeAdjustments(context, JSONArray())
        val retrieved = RadarState.getAltitudeAdjustments(context)
        assertNotNull(retrieved)
        assertEquals(0, retrieved!!.length())
    }

    @Test
    fun test_Radar_getLocation_errorPermissions() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.getLocation { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, callbackStatus)
    }

    @Test
    fun test_Radar_getLocation_errorLocation() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.getLocation { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, callbackStatus)
    }

    @Test
    fun test_Radar_getLocation_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null

        Radar.getLocation { status, location, _ ->
            callbackStatus = status
            callbackLocation = location
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
    }

    @Test
    fun test_Radar_trackOnce_errorPermissions() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, callbackStatus)
    }

    @Test
    fun test_Radar_trackOnce_errorLocation() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, callbackStatus)
    }

    @Test
    fun test_Radar_trackOnce_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackEvents: Array<RadarEvent>? = null
        var callbackUser: RadarUser? = null

        Radar.trackOnce { status, location, events, user ->
            callbackStatus = status
            callbackLocation = location
            callbackEvents = events
            callbackUser = user
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertEventsOk(callbackEvents)
        assertUserOk(callbackUser)
    }

    @Test
    fun test_Radar_trackOnce_success_flushesTraces() {
        val traceManager = Radar.traceManager!!
        traceManager.overrideSampledForTesting(true)
        traceManager.record(completedSpan("00000000000000a1"), traceManager.currentProjectFingerprint(), traceManager.currentSessionId())
        traceManager.awaitDiskForTesting()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")
        val location = Location("RadarSDK").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis()
        }

        val latch = CountDownLatch(1)
        Radar.trackOnce(location) { _, _, _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
        traceManager.awaitDiskForTesting()

        assertTrue(apiHelperMock.capturedTraceSpans().any { it.getString("spanId") == "00000000000000a1" })
        // The flush waits for the track's trace to end, so one upload holds the whole trace, root included.
        val uploads = apiHelperMock.capturedTracePayloads.map { payload ->
            val spans = payload.getJSONArray("resourceSpans").getJSONObject(0)
                .getJSONArray("scopeSpans").getJSONObject(0).getJSONArray("spans")
            (0 until spans.length()).map { spans.getJSONObject(it).getString("name") }
        }
        assertTrue(uploads.any { it.containsAll(listOf("radar.track_once_with_location", "POST /v1/track")) })
    }

    @Test
    fun test_Radar_getConfig_tracingEnabled_uploadsPendingSpans() {
        val traceManager = Radar.traceManager!!
        startNewSession()
        val sessionId = traceManager.currentSessionId()
        traceManager.record(completedSpan("00000000000000a3"), traceManager.currentProjectFingerprint(), sessionId)
        traceManager.awaitDiskForTesting()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponseQueues["v1/config"] = ArrayDeque(
            listOf(JSONObject().put("meta", JSONObject().put("sdkConfiguration", JSONObject().put("tracingEnabled", true))))
        )

        Radar.apiClient.getConfig("test")
        traceManager.flushAndWaitForTesting()

        assertEquals(RadarTraceManager.SamplingState.SAMPLED, traceManager.samplingState(sessionId))
        assertTrue(apiHelperMock.capturedTraceSpans().any { it.getString("spanId") == "00000000000000a3" })
    }

    @Test
    fun test_Radar_getConfig_withoutTracingEnabled_deletesPendingSpans() {
        val traceManager = Radar.traceManager!!
        startNewSession()
        val sessionId = traceManager.currentSessionId()
        traceManager.record(completedSpan("00000000000000a4"), traceManager.currentProjectFingerprint(), sessionId)
        traceManager.awaitDiskForTesting()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponseQueues["v1/config"] = ArrayDeque(listOf(JSONObject().put("meta", JSONObject().put("sdkConfiguration", JSONObject()))))

        Radar.apiClient.getConfig("test")
        traceManager.awaitDiskForTesting()

        assertEquals(RadarTraceManager.SamplingState.NOT_SAMPLED, traceManager.samplingState(sessionId))
        assertTrue(File(context.noBackupFilesDir, "radar_traces").listFiles()!!.none { it.extension == "pending" })
    }

    @Test
    fun test_Radar_trackOnce_tracingEnabled_uploadsPendingSpans() {
        val traceManager = Radar.traceManager!!
        startNewSession()
        traceManager.record(completedSpan("00000000000000a5"), traceManager.currentProjectFingerprint(), traceManager.currentSessionId())
        traceManager.awaitDiskForTesting()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")!!.apply {
            getJSONObject("meta").put("featureSettings", JSONObject().put("tracingEnabled", true))
        }
        val location = Location("RadarSDK").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis()
        }

        val latch = CountDownLatch(1)
        Radar.trackOnce(location) { _, _, _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
        traceManager.flushAndWaitForTesting()

        assertTrue(apiHelperMock.capturedTraceSpans().any { it.getString("spanId") == "00000000000000a5" })
    }

    @Test
    fun test_Radar_initialize_flushesTracesFromPreviousSession() {
        Radar.traceManager?.shutdownForTesting()
        Radar.traceManager = null
        // Spans persisted by a previous process.
        val previous = RadarTraceManager(context, Radar.apiClient, Radar.logger).also { it.overrideSampledForTesting(true) }
        previous.record(completedSpan("00000000000000a2"), previous.currentProjectFingerprint(), previous.currentSessionId())
        previous.awaitDiskForTesting()
        previous.shutdownForTesting()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = JSONObject()

        Radar.initialize(context, PUBLISHABLE_KEY)
        Radar.traceManager!!.awaitDiskForTesting()

        assertTrue(apiHelperMock.capturedTraceSpans().any { it.getString("spanId") == "00000000000000a2" })
    }

    @Test
    fun test_Radar_trackOnce_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackEvents: Array<RadarEvent>? = null
        var callbackUser: RadarUser? = null

        Radar.trackOnce(mockLocation) { status, location, events, user ->
            callbackStatus = status
            callbackLocation = location
            callbackEvents = events
            callbackUser = user
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertEventsOk(callbackEvents)
        assertUserOk(callbackUser)
    }

    @Test
    fun test_Radar_trackOnce_tracesEachStep() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackOnceLocation()

        trackOnceAndWait(beacons = false)

        val spans = uploadedTrace("radar.track_once")
        assertEquals(setOf("radar.track_once", "radar.location.get", "POST /v1/track"), spans.keys)

        val root = spans.getValue("radar.track_once")
        assertFalse(root.has("parentSpanId"))
        assertEquals("medium", traceAttribute(root, "radar.location.desired_accuracy")?.get("stringValue"))
        assertEquals(false, traceAttribute(root, "radar.beacons")?.get("boolValue"))
        assertNotNull(traceAttribute(root, "radar.app.foreground")?.get("boolValue"))
        assertNotNull(traceAttribute(root, "radar.location.accuracy_authorization")?.get("stringValue"))
        assertNull(traceAttribute(root, "radar.beacon.source"))

        val locationSpan = spans.getValue("radar.location.get")
        assertEquals(root.getString("spanId"), locationSpan.getString("parentSpanId"))
        assertEquals(65.0, traceAttribute(locationSpan, "radar.location.accuracy_m")!!.getDouble("doubleValue"), 0.0)
        assertNotNull(traceAttribute(locationSpan, "radar.location.age_ms")?.get("intValue"))
        assertEquals("radar.track_once", traceAttribute(locationSpan, "radar.operation")?.get("stringValue"))
        // Copied from the root, so location latency can be grouped by them.
        listOf("radar.location.desired_accuracy", "radar.app.foreground", "radar.location.accuracy_authorization").forEach { key ->
            val rootValue = traceAttribute(root, key)
            assertNotNull(key, rootValue)
            assertEquals(key, rootValue.toString(), traceAttribute(locationSpan, key).toString())
        }

        val trackSpan = spans.getValue("POST /v1/track")
        assertEquals(root.getString("spanId"), trackSpan.getString("parentSpanId"))
        assertEquals(RadarSpanKind.CLIENT.otlpValue, trackSpan.getInt("kind"))
        assertEquals("radar.track_once", traceAttribute(trackSpan, "radar.operation")?.get("stringValue"))
        assertEquals(
            "00-${root.getString("traceId")}-${trackSpan.getString("spanId")}-01",
            apiHelperMock.capturedHeadersByPath["v1/track"]?.get("traceparent")
        )
    }

    @Test
    fun test_Radar_trackOnce_beacons_tracesSearchAndRanging() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackOnceLocation()
        apiHelperMock.queueMockResponses(
            "v1/search/beacons",
            listOf(JSONObject().put("meta", JSONObject().put("code", 200)).put("beacons", JSONArray()))
        )

        trackOnceAndWait(beacons = true)

        val spans = uploadedTrace("radar.track_once")
        assertEquals(
            setOf("radar.track_once", "radar.location.get", "GET /v1/search/beacons", "radar.beacon.range", "POST /v1/track"),
            spans.keys
        )
        val root = spans.getValue("radar.track_once")
        assertEquals("search", traceAttribute(root, "radar.beacon.source")?.get("stringValue"))
        assertEquals("beacons", traceAttribute(spans.getValue("radar.beacon.range"), "radar.beacon.mode")?.get("stringValue"))

        val searchSpan = spans.getValue("GET /v1/search/beacons")
        assertEquals(root.getString("spanId"), searchSpan.getString("parentSpanId"))
        assertEquals(
            "00-${root.getString("traceId")}-${searchSpan.getString("spanId")}-01",
            apiHelperMock.capturedHeadersByPath["v1/search/beacons"]?.get("traceparent")
        )
    }

    @Test
    fun test_Radar_trackOnce_location_tracesTrackRequest() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val location = mockTrackOnceLocation()

        val latch = CountDownLatch(1)
        Radar.trackOnce(location) { _, _, _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

        val spans = uploadedTrace("radar.track_once_with_location")
        assertEquals(setOf("radar.track_once_with_location", "POST /v1/track"), spans.keys)
        val root = spans.getValue("radar.track_once_with_location")
        assertNull(traceAttribute(root, "radar.location.desired_accuracy"))
        assertNull(traceAttribute(root, "radar.beacons"))
    }

    @Test
    fun test_Radar_trackOnce_replay_tracesReplayRequestInsteadOfTrack() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val location = mockTrackOnceLocation()
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(
            context,
            RadarTrackingOptions.fromJson(RadarTrackingOptions.EFFICIENT.toJson()).apply {
                replay = RadarTrackingOptions.RadarTrackingOptionsReplay.ALL
            }
        )
        Radar.isFlushingReplays = false
        Radar.addReplay(JSONObject().put("replayed", true))

        try {
            val latch = CountDownLatch(1)
            Radar.trackOnce(location) { _, _, _, _ -> latch.countDown() }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

            assertEquals("v1/track/replay", apiHelperMock.lastCapturedPath)
            val spans = uploadedTrace("radar.track_once_with_location")
            assertEquals(setOf("radar.track_once_with_location", "POST /v1/track/replay"), spans.keys)
            assertEquals(true, traceAttribute(spans.getValue("radar.track_once_with_location"), "radar.track.replayed")?.get("boolValue"))
            assertEquals("2", traceAttribute(spans.getValue("POST /v1/track/replay"), "radar.replay.count")?.get("intValue"))
        } finally {
            RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
        }
    }

    @Test
    fun test_Radar_handleLocation_tracesTrackingUpdate() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val location = mockTrackOnceLocation()
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
        resetTrackingUpdateState()

        withTestLocationManager {
            Radar.handleLocation(context, location, Radar.RadarLocationSource.BACKGROUND_LOCATION)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        }

        val spans = uploadedTrace("radar.tracking_update")
        assertEquals(setOf("radar.tracking_update", "POST /v1/track"), spans.keys)

        val root = spans.getValue("radar.tracking_update")
        assertFalse(root.has("parentSpanId"))
        assertEquals("background_location", traceAttribute(root, "radar.location.source")?.get("stringValue"))
        assertNotNull(traceAttribute(root, "radar.track.stopped")?.get("boolValue"))
        assertEquals(false, traceAttribute(root, "radar.beacons")?.get("boolValue"))
        assertEquals(65.0, traceAttribute(root, "radar.location.accuracy_m")!!.getDouble("doubleValue"), 0.0)
        assertNotNull(traceAttribute(root, "radar.location.age_ms")?.get("intValue"))
        assertNotNull(traceAttribute(root, "radar.app.foreground")?.get("boolValue"))
        assertNull(traceAttribute(root, "radar.track.batched"))

        val trackSpan = spans.getValue("POST /v1/track")
        assertEquals(root.getString("spanId"), trackSpan.getString("parentSpanId"))
        assertEquals(
            "00-${root.getString("traceId")}-${trackSpan.getString("spanId")}-01",
            apiHelperMock.capturedHeadersByPath["v1/track"]?.get("traceparent")
        )
    }

    @Test
    fun test_Radar_handleLocation_batched_tracesWithoutTrackRequest() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val location = mockTrackOnceLocation()
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(
            context,
            RadarTrackingOptions.fromJson(RadarTrackingOptions.EFFICIENT.toJson()).apply { batchSize = 5 }
        )
        resetTrackingUpdateState()

        try {
            withTestLocationManager {
                Radar.handleLocation(context, location, Radar.RadarLocationSource.BACKGROUND_LOCATION)
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            }

            val spans = uploadedTrace("radar.tracking_update")
            assertEquals(setOf("radar.tracking_update"), spans.keys)
            assertEquals(true, traceAttribute(spans.getValue("radar.tracking_update"), "radar.track.batched")?.get("boolValue"))
        } finally {
            RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
            Radar.flushBatch()
        }
    }

    @Test
    fun test_Radar_handleLocation_noSyncedBeacons_discardsTrace() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val location = mockTrackOnceLocation()
        permissionsHelperMock.mockBluetoothPermissionsGranted = true
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(
            context,
            RadarTrackingOptions.fromJson(RadarTrackingOptions.EFFICIENT.toJson()).apply {
                sync = RadarTrackingOptions.RadarTrackingOptionsSync.EVENTS
                beacons = true
            }
        )
        val originalConfiguration = RadarSettings.getSdkConfiguration(context)
        RadarSettings.setSdkConfiguration(context, RadarSdkConfiguration.fromJson(JSONObject().put("useSyncRegion", true)))
        // Radar.syncManager keeps the context of the test class that initialized Radar first, so use one with this test's.
        val originalSyncManager = Radar.syncManager
        Radar.syncManager = RadarSyncManager(context, Radar.apiClient, Radar.logger)
        // A synced region around the location, with no beacons in it.
        Radar.syncManager.syncStore.write(
            RadarSyncState(syncedRegionCenter = RadarCoordinate(location.latitude, location.longitude), syncedRegionRadius = 1000.0)
        )
        resetTrackingUpdateState()

        try {
            withTestLocationManager {
                Radar.handleLocation(context, location, Radar.RadarLocationSource.BACKGROUND_LOCATION)
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            }

            // Nothing changed and no track was sent, so the update leaves no trace.
            Radar.traceManager!!.flushAndWaitForTesting()
            assertFalse(apiHelperMock.capturedTraceSpans().any { it.getString("name") == "radar.tracking_update" })
            assertNull(apiHelperMock.capturedHeadersByPath["v1/track"])
        } finally {
            Radar.syncManager.syncStore.clear()
            Radar.syncManager = originalSyncManager
            RadarSettings.setSdkConfiguration(context, originalConfiguration)
            RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
            permissionsHelperMock.mockBluetoothPermissionsGranted = null
        }
    }

    @Test
    fun test_Radar_handleLocation_syncedBeaconsNearby_tracesRangingWithoutTrack() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val location = mockTrackOnceLocation()
        permissionsHelperMock.mockBluetoothPermissionsGranted = true
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(
            context,
            RadarTrackingOptions.fromJson(RadarTrackingOptions.EFFICIENT.toJson()).apply {
                sync = RadarTrackingOptions.RadarTrackingOptionsSync.EVENTS
                beacons = true
            }
        )
        val originalConfiguration = RadarSettings.getSdkConfiguration(context)
        RadarSettings.setSdkConfiguration(context, RadarSdkConfiguration.fromJson(JSONObject().put("useSyncRegion", true)))
        // Radar.syncManager keeps the context of the test class that initialized Radar first, so use one with this test's.
        val originalSyncManager = Radar.syncManager
        Radar.syncManager = RadarSyncManager(context, Radar.apiClient, Radar.logger)
        // A synced region around the location, with a beacon at the location.
        val beacon = RadarBeacon(
            _id = "beacon",
            uuid = "2f234454-cf6d-4a0f-adf2-f4911ba9ffa6",
            major = "1",
            minor = "2",
            location = RadarCoordinate(location.latitude, location.longitude),
            type = RadarBeacon.RadarBeaconType.IBEACON
        )
        Radar.syncManager.syncStore.write(
            RadarSyncState(
                syncedRegionCenter = RadarCoordinate(location.latitude, location.longitude),
                syncedRegionRadius = 1000.0,
                syncedBeacons = listOf(beacon)
            )
        )
        resetTrackingUpdateState()

        try {
            withTestLocationManager {
                Radar.handleLocation(context, location, Radar.RadarLocationSource.BACKGROUND_LOCATION)
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            }

            // Nothing changed and no track was sent, but the update ranged beacons, so its trace is recorded.
            val spans = uploadedTrace("radar.tracking_update")
            assertEquals(setOf("radar.tracking_update", "radar.beacon.range"), spans.keys)
            assertEquals("sync_region", traceAttribute(spans.getValue("radar.tracking_update"), "radar.beacon.source")?.get("stringValue"))
            assertNull(apiHelperMock.capturedHeadersByPath["v1/track"])
        } finally {
            Radar.syncManager.syncStore.clear()
            Radar.syncManager = originalSyncManager
            RadarSettings.setSdkConfiguration(context, originalConfiguration)
            RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
            permissionsHelperMock.mockBluetoothPermissionsGranted = null
        }
    }

    @Test
    fun test_Radar_handleLocation_rebuiltLocation_tracesAgeFromWallClock() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackOnceLocation()
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
        resetTrackingUpdateState()
        // Time since boot, which an age computed from a missing elapsedRealtimeNanos would report.
        ShadowSystemClock.advanceBy(Duration.ofHours(1))

        // Built like RadarState rebuilds a location: time is restored, elapsedRealtimeNanos isn't.
        val rebuilt = Location("RadarSDK").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis() - 5_000
        }
        assertEquals(0L, rebuilt.elapsedRealtimeNanos)

        withTestLocationManager {
            Radar.handleLocation(context, rebuilt, Radar.RadarLocationSource.BACKGROUND_LOCATION)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        }

        val root = uploadedTrace("radar.tracking_update").getValue("radar.tracking_update")
        val ageMs = traceAttribute(root, "radar.location.age_ms")!!.getString("intValue").toLong()
        assertTrue("age_ms = $ageMs", ageMs in 5_000L..6_000L)
    }

    @Test
    fun test_RadarJobScheduler_rebuiltLocation_tracksAgeNotTimeSinceBoot() {
        mockTrackOnceLocation()
        RadarSettings.removeRemoteTrackingOptions(context)
        RadarSettings.setTrackingOptions(context, RadarTrackingOptions.EFFICIENT)
        resetTrackingUpdateState()
        // Time since boot, which the track would report as the location's age if elapsedRealtimeNanos were lost.
        ShadowSystemClock.advanceBy(Duration.ofHours(1))

        val location = Location("fused").apply {
            latitude = 40.78382
            longitude = -73.97536
            accuracy = 65f
            time = System.currentTimeMillis() - 5_000
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - 5_000_000_000
        }
        val extras = RadarJobScheduler.locationExtras(location, Radar.RadarLocationSource.BACKGROUND_LOCATION)
        val rebuilt = RadarJobScheduler.locationFromExtras(extras)
        assertEquals(location.elapsedRealtimeNanos, rebuilt.elapsedRealtimeNanos)

        // Background tracks always send updatedAtMsDiff; foreground ones depend on SDK configuration.
        val wasForeground = RadarActivityLifecycleCallbacks.foreground
        setActivityForegroundForTest(false)
        try {
            withTestLocationManager {
                Radar.handleLocation(context, rebuilt, Radar.RadarLocationSource.BACKGROUND_LOCATION)
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            }
        } finally {
            setActivityForegroundForTest(wasForeground)
        }

        val params = apiHelperMock.lastCapturedParams!!
        assertEquals(location.elapsedRealtimeNanos / 1_000_000, params.getLong("locationMs"))
        assertEquals(5_000L, params.getLong("updatedAtMsDiff"))
    }

    /**
     * Makes the next tracking update reach sendLocation, as the first update after install does: it skips the desired
     * sync interval check, and isn't dropped as older than a last moved time left by an earlier test.
     */
    private fun resetTrackingUpdateState() {
        context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE).edit().remove("last_sent_at").commit()
        RadarState.setLastMovedAt(context, 0L)
    }

    /**
     * Radar.locationManager is created once per JVM, with whichever test class initialized Radar first, so tracking
     * update tests use one built with this test's context and API client.
     */
    private fun withTestLocationManager(block: () -> Unit) {
        val originalLocationManager = Radar.locationManager
        Radar.locationManager = RadarLocationManager(
            context,
            Radar.apiClient,
            Radar.logger,
            Radar.batteryManager,
            Radar.RadarLocationServicesProvider.GOOGLE,
            permissionsHelperMock
        ).apply { locationClient = locationClientMock }
        try {
            block()
        } finally {
            Radar.locationManager = originalLocationManager
        }
    }

    @Test
    fun test_Radar_inAppMessaging_flow() {
        // Create a mock Activity for testing
        val mockActivity = Robolectric.buildActivity(Activity::class.java).create().get()

        // Create a mock in-app message receiver that tracks method calls
        val mockInAppMessageReceiver = object : RadarInAppMessageReceiver {
            var onNewInAppMessageCalled = false
            var createInAppMessageViewCalled = false
            override fun onNewInAppMessage(inAppMessage: RadarInAppMessage) {
                onNewInAppMessageCalled = true
                Radar.showInAppMessage(inAppMessage)
            }

            override fun createInAppMessageView(
                context: Context,
                inAppMessage: RadarInAppMessage,
                onDismissListener: (() -> Unit)?,
                onInAppMessageButtonClicked: (() -> Unit)?,
                onViewReady: (View) -> Unit
            ) {
                createInAppMessageViewCalled = true
                // Create a simple view and call onViewReady immediately for testing
                val view = View(context)
                onViewReady(view)
            }
        }

        // Initialize Radar with the mock Activity to ensure inAppMessageManager is created
        Radar.initialize(mockActivity, PUBLISHABLE_KEY)

        // Set the mock receiver
        Radar.setInAppMessageReceiver(mockInAppMessageReceiver)

        // Set up permissions and location
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        // Mock API response with inAppMessages
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS

        // Create a track response with inAppMessages field
        val trackResponse = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        val inAppMessagesArray = JSONArray()
        val inAppMessageJson = JSONObject("{\"title\":{\"text\":\"hello\",\"color\":\"#000000\"},\"body\":{\"text\":\"I'm a test message\",\"color\":\"#000000\"},\"button\":{\"text\":\"press me\",\"color\":\"#000000\",\"backgroundColor\":\"#FF6B8D\",\"url\":\"https://www.google.com\"},\"metadata\":{\"test\":\"test\"}}")
        inAppMessagesArray.put(inAppMessageJson)
        trackResponse.put("inAppMessages", inAppMessagesArray)

        apiHelperMock.addMockResponse("v1/track", trackResponse)

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        // Call the main track method
        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        // Verify the track call was successful
        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Verify that the in-app message receiver methods were called
        assertTrue("onNewInAppMessage should have been called", mockInAppMessageReceiver.onNewInAppMessageCalled)
        assertTrue("createInAppMessageView should have been called", mockInAppMessageReceiver.createInAppMessageViewCalled)
    }

    @Test
    fun test_Radar_inAppMessaging_discard_operation() {
        // Create a mock Activity for testing
        val mockActivity = Robolectric.buildActivity(Activity::class.java).create().get()

        // Create a mock in-app message receiver that returns DISCARD
        val mockInAppMessageReceiver = object : RadarInAppMessageReceiver {
            var onNewInAppMessageCalled = false
            var createInAppMessageViewCalled = false

            override fun onNewInAppMessage(inAppMessage: RadarInAppMessage) {
                onNewInAppMessageCalled = true
            }

            override fun createInAppMessageView(
                context: Context,
                inAppMessage: RadarInAppMessage,
                onDismissListener: (() -> Unit)?,
                onInAppMessageButtonClicked: (() -> Unit)?,
                onViewReady: (View) -> Unit
            ) {
                createInAppMessageViewCalled = true
                // Create a simple view and call onViewReady immediately for testing
                val view = View(context)
                onViewReady(view)
            }
        }

        // Initialize Radar with the mock Activity to ensure inAppMessageManager is created
        Radar.initialize(mockActivity, PUBLISHABLE_KEY)

        // Set the mock receiver
        Radar.setInAppMessageReceiver(mockInAppMessageReceiver)

        // Set up permissions and location
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        // Mock API response with inAppMessages
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS

        // Create a track response with inAppMessages field
        val trackResponse = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        val inAppMessagesArray = JSONArray()
        val inAppMessageJson = JSONObject("{\"title\":{\"text\":\"hello\",\"color\":\"#000000\"},\"body\":{\"text\":\"I'm a test message\",\"color\":\"#000000\"},\"button\":{\"text\":\"press me\",\"color\":\"#000000\",\"backgroundColor\":\"#FF6B8D\",\"url\":\"https://www.google.com\"},\"metadata\":{\"test\":\"test\"}}")
        inAppMessagesArray.put(inAppMessageJson)
        trackResponse.put("inAppMessages", inAppMessagesArray)

        apiHelperMock.addMockResponse("v1/track", trackResponse)

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        // Call the main track method
        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        // Verify the track call was successful
        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Verify that onNewInAppMessage was called but createInAppMessageView was not (due to DISCARD)
        assertTrue("onNewInAppMessage should have been called", mockInAppMessageReceiver.onNewInAppMessageCalled)
        assertFalse("createInAppMessageView should not have been called when DISCARD is returned", mockInAppMessageReceiver.createInAppMessageViewCalled)
    }

    @Test
    fun test_RadarTrackingOptions_presetDefaults_haveZeroBatching() {
        for (preset in listOf(
            RadarTrackingOptions.CONTINUOUS,
            RadarTrackingOptions.RESPONSIVE,
            RadarTrackingOptions.EFFICIENT
        )) {
            assertEquals(0, preset.batchInterval)
            assertEquals(0, preset.batchSize)
        }
    }

    @Test
    fun test_Radar_startTracking_continuous() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()

        val options = RadarTrackingOptions.CONTINUOUS
        Radar.startTracking(options)
        assertEquals(options, Radar.getTrackingOptions())
        assertTrue(Radar.isTracking())
    }

    @Test
    fun test_Radar_startTracking_continuous_foregroundServiceNotDeclared() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()
        shadowOf(context.packageManager).removeService(ComponentName(context, RadarForegroundService::class.java))
        RadarForegroundService.started = false
        val application = context as Application
        shadowOf(application).clearStartedServices()

        Radar.startTracking(RadarTrackingOptions.CONTINUOUS)

        assertTrue(Radar.isTracking())
        assertFalse(RadarForegroundService.started)
        assertNull(shadowOf(application).nextStartedService)
    }

    private fun declareForegroundService() {
        shadowOf(context.packageManager).addOrUpdateService(
            ServiceInfo().apply {
                packageName = context.packageName
                name = RadarForegroundService::class.java.name
            }
        )
    }

    @Test
    fun test_Radar_startTracking_continuous_foregroundServiceDeclared() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()
        RadarForegroundService.started = false
        val application = context as Application
        shadowOf(application).clearStartedServices()
        Radar.setForegroundServiceOptions(RadarTrackingOptions.RadarTrackingOptionsForegroundService(updatesOnly = false))

        try {
            Radar.startTracking(RadarTrackingOptions.CONTINUOUS)

            assertTrue(RadarForegroundService.started)
            val intent = shadowOf(application).nextStartedService
            assertEquals(RadarForegroundService::class.java.name, intent.component?.className)
            assertEquals("start", intent.action)
        } finally {
            Radar.stopTracking()
            RadarForegroundService.started = false
        }
    }

    @Test
    fun test_Radar_startTracking_responsive() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()

        val options = RadarTrackingOptions.RESPONSIVE
        Radar.startTracking(options)
        assertEquals(options, Radar.getTrackingOptions())
        assertTrue(Radar.isTracking())
    }

    @Test
    fun test_Radar_startTracking_efficient() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()

        val options = RadarTrackingOptions.EFFICIENT
        Radar.startTracking(options)
        assertEquals(options, Radar.getTrackingOptions())
        assertTrue(Radar.isTracking())
    }

    @Test
    fun test_Radar_startTracking_custom() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()

        Radar.setForegroundServiceOptions(
            RadarTrackingOptions.RadarTrackingOptionsForegroundService(
                text = "Text",
                title = "Title",
                icon = 1337,
                iconString = "test",
                updatesOnly = true,
                iconColor = "#FF0000"
            )
        )

        val options = RadarTrackingOptions.EFFICIENT
        options.desiredAccuracy = RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.LOW
        val now = Date()
        options.startTrackingAfter = now
        options.stopTrackingAfter = Date(now.time + 1000)
        options.sync = RadarTrackingOptions.RadarTrackingOptionsSync.NONE
        options.syncGeofences = RadarTrackingOptionsSyncGeofences.NEAREST
        options.syncGeofencesLimit = 100
        Radar.startTracking(options)
        assertEquals(options, Radar.getTrackingOptions())
        assertTrue(Radar.isTracking())
    }

    @Test
    fun test_Radar_startTracking_custom_enum_int() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()

        val options = RadarTrackingOptions.CONTINUOUS
        options.desiredAccuracy = RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.LOW
        options.replay = RadarTrackingOptions.RadarTrackingOptionsReplay.STOPS
        options.sync = RadarTrackingOptions.RadarTrackingOptionsSync.NONE
        val json = options.toJson()
        json.put("desiredAccuracy", 1)
        json.put("replay", 1)
        json.put("sync", 0)
        val newOptions = RadarTrackingOptions.fromJson(json)
        Radar.startTracking(newOptions)
        assertEquals(newOptions, Radar.getTrackingOptions())
        assertEquals(newOptions, options)
        assertTrue(Radar.isTracking())
    }

    @Test
    fun test_Radar_startTracking_custom_enum_string() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true

        Radar.stopTracking()

        val options = RadarTrackingOptions.CONTINUOUS
        options.desiredAccuracy = RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.LOW
        options.replay = RadarTrackingOptions.RadarTrackingOptionsReplay.STOPS
        options.sync = RadarTrackingOptions.RadarTrackingOptionsSync.NONE
        val json = options.toJson()
        json.put("desiredAccuracy", "low")
        json.put("replay", "stops")
        json.put("sync", "none")
        val newOptions = RadarTrackingOptions.fromJson(json)
        Radar.startTracking(newOptions)
        assertEquals(newOptions, Radar.getTrackingOptions())
        assertEquals(newOptions, options)
        assertTrue(Radar.isTracking())
    }

    @Test
    fun test_RadarTrackingOptions_batching_serializeRoundTrip() {
        val options = RadarTrackingOptions.RESPONSIVE.copy(
            batchInterval = 30,
            batchSize = 5
        )

        val json = options.toJson()
        assertEquals(30, json.getInt("batchInterval"))
        assertEquals(5, json.getInt("batchSize"))

        val decoded = RadarTrackingOptions.fromJson(json)
        assertEquals(30, decoded.batchInterval)
        assertEquals(5, decoded.batchSize)
        assertEquals(options, decoded)
    }

    @Test
    fun test_Radar_stopTracking() {
        Radar.stopTracking()
        assertFalse(Radar.isTracking())
    }

    // DEFAULT means the manifest value, which is enabled
    private fun bootReceiverEnabled(): Boolean {
        val component = ComponentName(context, RadarBootReceiver::class.java)
        return context.packageManager.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    @Test
    fun test_RadarBootReceiver_disabledWhenNotTracking() {
        Radar.stopTracking()
        assertFalse(bootReceiverEnabled())
    }

    @Test
    fun test_RadarBootReceiver_enabledWhileTracking() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        Radar.stopTracking()

        Radar.startTracking(RadarTrackingOptions.EFFICIENT)
        assertTrue(bootReceiverEnabled())

        Radar.stopTracking()
        assertFalse(bootReceiverEnabled())
    }

    @Test
    fun test_RadarBootReceiver_updateUsesSavedState() {
        Radar.stopTracking()
        assertEquals(false, RadarSettings.getBootReceiverEnabled(context))

        // the receiver's real state disagrees with the saved state
        val component = ComponentName(context, RadarBootReceiver::class.java)
        context.packageManager.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)

        // nothing changed, so update() trusts the saved state and doesn't call PackageManager
        RadarBootReceiver.update(context, Radar.logger)
        assertTrue(bootReceiverEnabled())
    }

    @Test
    fun test_RadarBootReceiver_reconciledOnAppOpen() {
        val sdkConfiguration = RadarSettings.getSdkConfiguration(context)
        Radar.stopTracking()
        assertFalse(bootReceiverEnabled())

        // tracking state changed without going through the SDK, leaving the receiver out of sync
        RadarSettings.setTracking(context, true)
        assertFalse(bootReceiverEnabled())

        try {
            apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
            apiHelperMock.queueMockResponses("v1/config", listOf(JSONObject("""{"meta":{"code":200}}""")))
            Radar.initialized = false
            Radar.initialize(context, PUBLISHABLE_KEY)
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

            assertTrue(bootReceiverEnabled())
        } finally {
            Radar.stopTracking()
            RadarSettings.setSdkConfiguration(context, sdkConfiguration)
        }
    }

    @Test
    fun test_RadarBootReceiver_enabledForDelayedTripTracking() {
        Radar.stopTracking()
        assertFalse(bootReceiverEnabled())

        val trackingOptions = RadarTrackingOptions.CONTINUOUS.copy(
            startTrackingAfter = Date(System.currentTimeMillis() + 60 * 60 * 1000)
        )
        val latch = CountDownLatch(1)
        Radar.startTrip(getTestTripOptions(), trackingOptions) { _, _, _ ->
            assertFalse(Radar.isTracking())
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertTrue(bootReceiverEnabled())

        Radar.stopTracking()
        assertFalse(bootReceiverEnabled())
    }

    @Test
    fun test_RadarBootReceiver_notTracking_disablesWithoutRestoring() {
        Radar.stopTracking()
        // the receiver is still in its manifest-default state even though the saved state says disabled,
        // e.g. after a backup restored old preferences
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, RadarBootReceiver::class.java),
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP
        )

        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            val getLastLocationCount = locationClientMock.getLastLocationCount
            RadarBootReceiver().onReceive(context, Intent(action))

            assertFalse(bootReceiverEnabled())
            assertEquals(getLastLocationCount, locationClientMock.getLastLocationCount)
        }
    }

    @Test
    fun test_RadarBootReceiver_tracking_restores() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        Radar.startTracking(RadarTrackingOptions.EFFICIENT)

        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            val getLastLocationCount = locationClientMock.getLastLocationCount
            RadarBootReceiver().onReceive(context, Intent(action))

            assertEquals(getLastLocationCount + 1, locationClientMock.getLastLocationCount)
            assertTrue(bootReceiverEnabled())
        }

        Radar.stopTracking()
    }

    @Test
    fun test_Radar_mockTracking() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/route_distance.json")

        val origin = Location("RadarSDK")
        origin.latitude = 40.78382
        origin.longitude = -73.97536

        val destination = Location("RadarSDK")
        destination.latitude = 40.70390
        destination.longitude = -73.98670

        val steps = 20
        val latch = CountDownLatch(steps)

        Radar.mockTracking(origin, destination, Radar.RadarRouteMode.CAR, steps, 1) { _, _, _, _ ->
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    @Test
    fun test_Radar_acceptEventId() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/events_verification.json")
        Radar.acceptEvent("eventId")
    }

    @Test
    fun test_Radar_acceptEventId_verifiedPlaceId() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/events_verification.json")
        Radar.acceptEvent("eventId", "verifiedPlaceId")
    }

    @Test
    fun test_Radar_rejectEventId() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/events_verification.json")
        Radar.rejectEvent("eventId")
    }

    @Test
    fun test_Radar_startTrip() {
        val tripOptions = getTestTripOptions()

        Radar.startTrip(tripOptions) { status, trip, events ->
            assertEquals(tripOptions, Radar.getTripOptions())
            assertFalse(Radar.isTracking())
        }
    }

    @Test
    fun test_Radar_startTrip_trackingOptions() {
        // responsive mode before trip
        val responsive = RadarTrackingOptions.RESPONSIVE
        Radar.startTracking(responsive)
        assertTrue(Radar.isTracking())

        val tripOptions = getTestTripOptions()

        val latch = CountDownLatch(1)

        // start trip w/ continuous mode
        val onTripTrackingOptions = RadarTrackingOptions.CONTINUOUS
        Radar.startTrip(tripOptions, onTripTrackingOptions) { status, trip, events ->
            assertEquals(tripOptions, Radar.getTripOptions())
            assertEquals(onTripTrackingOptions, Radar.getTrackingOptions())
            assertEquals(responsive, RadarSettings.getPreviousTrackingOptions(context))
            assertTrue(Radar.isTracking())
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        val latch2 = CountDownLatch(1)

        // returns back to responsive mode after trip
        Radar.completeTrip { _, _, _ ->
            assertEquals(null, RadarSettings.getPreviousTrackingOptions(context))
            assertEquals(responsive, Radar.getTrackingOptions())
            assertTrue(Radar.isTracking())
            latch2.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch2.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    @Test
    fun test_Radar_startTrip_appliesRemoteTrackingOptions() {
        try {
            // Start with responsive tracking and no previously cached remote options.
            RadarSettings.removeRemoteTrackingOptions(context)
            Radar.startTracking(RadarTrackingOptions.RESPONSIVE)
            assertEquals(RadarTrackingOptions.RESPONSIVE, Radar.getTrackingOptions())

            // Set up permissions and location
            permissionsHelperMock.mockFineLocationPermissionGranted = true
            val mockLocation = Location("RadarSDK")
            mockLocation.latitude = 40.78382
            mockLocation.longitude = -73.97536
            mockLocation.accuracy = 65f
            mockLocation.time = System.currentTimeMillis()
            locationClientMock.mockLocation = mockLocation

            // Set up track call to at the end of startTrip to return remote "on-trip" settings of Continuous
            apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
            apiHelperMock.addMockResponse("v1/track", trackResponseWithTrackingOptions(RadarTrackingOptions.CONTINUOUS))

            val startLatch = CountDownLatch(1)
            Radar.startTrip(getTestTripOptions()) { status, _, _ ->
                assertEquals(Radar.RadarStatus.SUCCESS, status)
                assertEquals(RadarTrackingOptions.CONTINUOUS, Radar.getTrackingOptions())
                assertTrue(Radar.isTracking())
                startLatch.countDown()
            }

            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            assertTrue(startLatch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

            // Set up /track call to return default remote settings of Responsive once trip is completed
            apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
            apiHelperMock.addMockResponse("v1/track", trackResponseWithTrackingOptions(RadarTrackingOptions.RESPONSIVE))

            val completeLatch = CountDownLatch(1)
            Radar.completeTrip { status, _, _ ->
                assertEquals(Radar.RadarStatus.SUCCESS, status)
                assertEquals(RadarTrackingOptions.RESPONSIVE, Radar.getTrackingOptions())
                assertTrue(Radar.isTracking())
                completeLatch.countDown()
            }

            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            assertTrue(completeLatch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))
        } finally {
            apiHelperMock.mockResponseQueues.clear()
            RadarSettings.setTrip(context, null)
            RadarSettings.setTripOptions(context, null)
            RadarSettings.removeRemoteTrackingOptions(context)
            RadarSettings.removePreviousTrackingOptions(context)
            Radar.stopTracking()
        }
    }

    @Test
    fun test_Radar_startTrip_scheduledArrivalAt() {
        val tripOptions = getTestTripOptions()
        assertNull(tripOptions.scheduledArrivalAt)
        val tripOptionsJson = tripOptions.toJson()
        assertFalse(tripOptionsJson.has("scheduledArrivalAt"))

        val newScheduledArrivalAt = Date()
        tripOptions.scheduledArrivalAt = newScheduledArrivalAt
        val newTripOptionsJson = tripOptions.toJson()
        assertEquals(newTripOptionsJson.getString("scheduledArrivalAt"), RadarUtils.dateToISOString(tripOptions.scheduledArrivalAt))
    }

    @Test
    fun test_Radar_startTrip_notTracking() {
        // not tracking before trip
        Radar.stopTracking()

        val tripOptions = getTestTripOptions()

        val latch = CountDownLatch(1)

        // start trip w/ continuous mode
        val continuous = RadarTrackingOptions.CONTINUOUS
        Radar.startTrip(tripOptions, continuous) { status, trip, events ->
            assertEquals(tripOptions, Radar.getTripOptions())
            assertEquals(continuous, Radar.getTrackingOptions())
            assertEquals(null, RadarSettings.getPreviousTrackingOptions(context))
            assertTrue(Radar.isTracking())
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        val latch2 = CountDownLatch(1)
        // returns back to not tracking after trip
        Radar.completeTrip { _, _, _ ->
            assertEquals(null, RadarSettings.getPreviousTrackingOptions(context))
            assertEquals(continuous, Radar.getTrackingOptions())
            assertFalse(Radar.isTracking())
            latch2.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch2.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    @Test
    fun test_Radar_completeTrip() {
        val latch = CountDownLatch(1)
        Radar.completeTrip { _, _, _ ->
            assertNull(Radar.getTripOptions())
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    @Test
    fun test_Radar_cancelTrip() {
        val latch = CountDownLatch(1)
        Radar.cancelTrip { _, _, _ ->
            assertNull(Radar.getTripOptions())
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    // region Trip Leg Integration Tests

    @Test
    fun test_RadarTrip_fromJson_parsesLegsAndCurrentLeg() {
        val response = tripWithLegsResponse()!!
        val tripObj = response.getJSONObject("trip")
        val trip = RadarTrip.fromJson(tripObj)

        assertNotNull(trip)
        assertEquals("trip_abc123", trip!!._id)
        assertEquals("leg_001", trip.currentLegId)
        assertNotNull(trip.legs)
        assertEquals(2, trip.legs!!.size)

        val leg1 = trip.legs!![0]
        assertEquals("leg_001", leg1._id)
        assertEquals(RadarTripLeg.RadarTripLegStatus.STARTED, leg1.status)
        assertEquals("store", leg1.destinationGeofenceTag)

        val leg2 = trip.legs!![1]
        assertEquals("leg_002", leg2._id)
        assertEquals(RadarTripLeg.RadarTripLegStatus.PENDING, leg2.status)
        assertEquals("warehouse", leg2.destinationGeofenceTag)
    }

    @Test
    fun test_RadarTrip_toJson_includesLegsAndCurrentLeg() {
        val response = tripWithLegsResponse()!!
        val tripObj = response.getJSONObject("trip")
        val trip = RadarTrip.fromJson(tripObj)!!

        val dict = trip.toJson()
        assertNotNull(dict.optJSONArray("legs"))
        assertEquals(2, dict.getJSONArray("legs").length())
        assertEquals("leg_001", dict.optString("currentLeg"))
    }

    @Test
    fun test_RadarTripOptions_legsSerializationRoundTrip() {
        val options = RadarTripOptions("trip-1")
        options.destinationGeofenceTag = "store"
        options.destinationGeofenceExternalId = "store-1"

        val leg = RadarTripLeg.forGeofence("warehouse", "wh-1")
        leg.stopDuration = 10
        options.legs = arrayOf(leg)

        val json = options.toJson()
        assertTrue(json.has("legs"))

        val restored = RadarTripOptions.fromJson(json)
        assertNotNull(restored.legs)
        assertEquals(1, restored.legs!!.size)
        assertEquals("warehouse", restored.legs!![0].destinationGeofenceTag)
    }

    @Test
    fun test_RadarTripOptions_equals_accountsForLegs() {
        val options1 = RadarTripOptions("trip-1")
        options1.destinationGeofenceTag = "store"
        options1.destinationGeofenceExternalId = "store-1"

        val options2 = RadarTripOptions("trip-1")
        options2.destinationGeofenceTag = "store"
        options2.destinationGeofenceExternalId = "store-1"

        val leg = RadarTripLeg.forAddress("123 St")
        options1.legs = arrayOf(leg)

        assertNotEquals(options1, options2)

        options2.legs = arrayOf(leg)
        assertEquals(options1, options2)
    }

    @Test
    fun test_Radar_getTrip_returnsNullWhenNoTrip() {
        RadarSettings.setTrip(context, null)
        assertNull(Radar.getTrip())
    }

    @Test
    fun test_Radar_getTrip_returnsStoredTrip() {
        val response = tripWithLegsResponse()!!
        val trip = RadarTrip.fromJson(response.getJSONObject("trip"))
        RadarSettings.setTrip(context, trip)

        val retrieved = Radar.getTrip()
        assertNotNull(retrieved)
        assertEquals("trip_abc123", retrieved!!._id)
        assertEquals(2, retrieved.legs!!.size)
        assertEquals("leg_001", retrieved.currentLegId)

        RadarSettings.setTrip(context, null)
    }

    @Test
    fun test_Radar_startTrip_storesTrip() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = tripWithLegsResponse()

        val tripOptions = RadarTripOptions("order-456")
        tripOptions.destinationGeofenceTag = "store"
        tripOptions.destinationGeofenceExternalId = "store-1"

        val latch = CountDownLatch(1)

        Radar.startTrip(tripOptions) { status, trip, events ->
            assertEquals(Radar.RadarStatus.SUCCESS, status)
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        val storedTrip = RadarSettings.getTrip(context)
        assertNotNull(storedTrip)
        assertEquals("trip_abc123", storedTrip!!._id)

        RadarSettings.setTrip(context, null)
        RadarSettings.setTripOptions(context, null)
    }

    @Test
    fun test_Radar_completeTrip_clearsTrip() {
        val response = tripWithLegsResponse()!!
        val trip = RadarTrip.fromJson(response.getJSONObject("trip"))
        RadarSettings.setTrip(context, trip)
        val tripOptions = RadarTripOptions("order-456")
        tripOptions.destinationGeofenceTag = "store"
        tripOptions.destinationGeofenceExternalId = "store-1"
        RadarSettings.setTripOptions(context, tripOptions)

        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = tripWithLegsResponse()

        // completeTrip() flushes a trackOnce() after completing. The track response should
        // reflect that the trip is over (no active trip), so the cleared trip stays cleared.
        val trackResponse = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        trackResponse.getJSONObject("user").remove("trip")
        apiHelperMock.addMockResponse("v1/track", trackResponse)

        val latch = CountDownLatch(1)

        Radar.completeTrip { _, _, _ ->
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertNull(RadarSettings.getTrip(context))
        assertNull(RadarSettings.getTripOptions(context))
    }

    @Test
    fun test_Radar_cancelTrip_clearsTrip() {
        val response = tripWithLegsResponse()!!
        val trip = RadarTrip.fromJson(response.getJSONObject("trip"))
        RadarSettings.setTrip(context, trip)
        val tripOptions = RadarTripOptions("order-456")
        tripOptions.destinationGeofenceTag = "store"
        tripOptions.destinationGeofenceExternalId = "store-1"
        RadarSettings.setTripOptions(context, tripOptions)

        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = tripWithLegsResponse()

        // cancelTrip() flushes a trackOnce() after canceling. The track response should
        // reflect that the trip is over (no active trip), so the cleared trip stays cleared.
        val trackResponse = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        trackResponse.getJSONObject("user").remove("trip")
        apiHelperMock.addMockResponse("v1/track", trackResponse)

        val latch = CountDownLatch(1)

        Radar.cancelTrip { _, _, _ ->
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertNull(RadarSettings.getTrip(context))
        assertNull(RadarSettings.getTripOptions(context))
    }

    @Test
    fun test_Radar_updateTripLeg_success() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = tripWithLegsResponse()

        val response = tripWithLegsResponse()!!
        val trip = RadarTrip.fromJson(response.getJSONObject("trip"))
        RadarSettings.setTrip(context, trip)

        val latch = CountDownLatch(1)

        Radar.updateTripLeg("trip_abc123", "leg_001", RadarTripLeg.RadarTripLegStatus.COMPLETED) { status, trip, leg, events ->
            assertEquals(Radar.RadarStatus.SUCCESS, status)
            assertNotNull(trip)
            assertNotNull(leg)
            assertEquals("trip_abc123", trip!!._id)
            assertEquals("leg_001", leg!!._id)
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertNotNull(RadarSettings.getTrip(context))

        RadarSettings.setTrip(context, null)
    }

    @Test
    fun test_Radar_updateTripLeg_verifiesRequestParams() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = tripWithLegsResponse()
        apiHelperMock.clearCapturedParams()

        val latch = CountDownLatch(1)

        Radar.updateTripLeg("trip_abc123", "leg_001", RadarTripLeg.RadarTripLegStatus.COMPLETED) { _, _, _, _ ->
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals("PATCH", apiHelperMock.lastCapturedMethod)
        assertTrue(apiHelperMock.lastCapturedPath!!.contains("v1/trips/trip_abc123/legs/leg_001"))
        assertEquals("completed", apiHelperMock.lastCapturedParams!!.getString("status"))
    }

    @Test
    fun test_Radar_updateTripLeg_noActiveTrip() {
        RadarSettings.setTrip(context, null)

        val latch = CountDownLatch(1)

        Radar.updateTripLeg(
            "leg_001",
            RadarTripLeg.RadarTripLegStatus.COMPLETED,
            object : Radar.RadarTripLegCallback {
                override fun onComplete(status: Radar.RadarStatus, trip: RadarTrip?, leg: RadarTripLeg?, events: Array<RadarEvent>?) {
                    assertEquals(Radar.RadarStatus.ERROR_BAD_REQUEST, status)
                    assertNull(trip)
                    assertNull(leg)
                    latch.countDown()
                }
            }
        )

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    @Test
    fun test_Radar_updateCurrentTripLeg_noCurrentLeg() {
        val tripObj = JSONObject()
        tripObj.put("_id", "trip_abc123")
        tripObj.put("externalId", "order-456")
        tripObj.put("metadata", JSONObject())
        tripObj.put("mode", "car")
        tripObj.put("destinationGeofenceTag", "store")
        tripObj.put("destinationGeofenceExternalId", "store-1")
        val destLoc = JSONObject()
        destLoc.put("type", "Point")
        val coords = JSONArray()
        coords.put(-73.975365)
        coords.put(40.783825)
        destLoc.put("coordinates", coords)
        tripObj.put("destinationLocation", destLoc)
        val eta = JSONObject()
        eta.put("distance", 1000)
        eta.put("duration", 5)
        tripObj.put("eta", eta)
        tripObj.put("status", "started")
        val trip = RadarTrip.fromJson(tripObj)
        RadarSettings.setTrip(context, trip)
        assertNull(trip!!.currentLegId)
        val latch = CountDownLatch(1)
        Radar.updateCurrentTripLeg(
            RadarTripLeg.RadarTripLegStatus.COMPLETED,
            object : Radar.RadarTripLegCallback {
                override fun onComplete(status: Radar.RadarStatus, trip: RadarTrip?, leg: RadarTripLeg?, events: Array<RadarEvent>?) {
                    assertEquals(Radar.RadarStatus.ERROR_BAD_REQUEST, status)
                    latch.countDown()
                }
            }
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
        RadarSettings.setTrip(context, null)
    }

    @Test
    fun test_Radar_reorderTripLegs_success() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = tripWithLegsResponse()
        apiHelperMock.clearCapturedParams()

        val latch = CountDownLatch(1)

        Radar.reorderTripLegs("trip_abc123", arrayOf("leg_002", "leg_001")) { status, trip, events ->
            assertEquals(Radar.RadarStatus.SUCCESS, status)
            assertNotNull(trip)
            assertEquals("trip_abc123", trip!!._id)
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals("PUT", apiHelperMock.lastCapturedMethod)
        assertTrue(apiHelperMock.lastCapturedPath!!.contains("v1/trips/trip_abc123/legs"))
        val sentLegIds = apiHelperMock.lastCapturedParams!!.getJSONArray("legs")
        assertEquals("leg_002", sentLegIds.getString(0))
        assertEquals("leg_001", sentLegIds.getString(1))
    }

    @Test
    fun test_Radar_reorderTripLegs_noActiveTrip() {
        RadarSettings.setTrip(context, null)

        val latch = CountDownLatch(1)

        Radar.reorderTripLegs(
            arrayOf("leg_001", "leg_002"),
            object : Radar.RadarTripCallback {
                override fun onComplete(status: Radar.RadarStatus, trip: RadarTrip?, events: Array<RadarEvent>?) {
                    assertEquals(Radar.RadarStatus.ERROR_BAD_REQUEST, status)
                    assertNull(trip)
                    latch.countDown()
                }
            }
        )

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
    }

    @Test
    fun test_RadarSettings_tripPersistence() {
        RadarSettings.setTrip(context, null)
        assertNull(RadarSettings.getTrip(context))

        val response = tripWithLegsResponse()!!
        val trip = RadarTrip.fromJson(response.getJSONObject("trip"))
        RadarSettings.setTrip(context, trip)

        val retrieved = RadarSettings.getTrip(context)
        assertNotNull(retrieved)
        assertEquals("trip_abc123", retrieved!!._id)
        assertEquals(2, retrieved.legs!!.size)
        assertEquals("leg_001", retrieved.currentLegId)

        RadarSettings.setTrip(context, null)
        assertNull(RadarSettings.getTrip(context))
    }

    @Test
    fun test_Radar_getContext_errorPermissions() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.getContext { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, callbackStatus)
    }

    @Test
    fun test_Radar_getContext_errorLocation() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.getContext { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, callbackStatus)
    }

    @Test
    fun test_Radar_getContext_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/context.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackContext: RadarContext? = null

        Radar.getContext { status, location, context ->
            callbackStatus = status
            callbackLocation = location
            callbackContext = context
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertContextOk(callbackContext)
    }

    @Test
    fun test_Radar_getContext_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/context.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackContext: RadarContext? = null

        Radar.getContext(mockLocation) { status, location, context ->
            callbackStatus = status
            callbackLocation = location
            callbackContext = context
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertContextOk(callbackContext)
    }

    @Test
    fun test_Radar_searchPlaces_errorPermissions() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.searchPlaces(1000, arrayOf("walmart"), null, null, null, null, 100) { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, callbackStatus)
    }

    @Test
    fun test_Radar_searchPlaces_errorLocation() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.searchPlaces(1000, arrayOf("walmart"), null, null, null, null, 100) { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, callbackStatus)
    }

    @Test
    fun test_Radar_searchPlaces_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_places.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackPlaces: Array<RadarPlace>? = null

        Radar.searchPlaces(1000, arrayOf("walmart"), null, null, null, null, 100) { status, location, places ->
            callbackStatus = status
            callbackLocation = location
            callbackPlaces = places
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertPlacesOk(callbackPlaces)
    }

    @Test
    fun test_Radar_searchPlacesWithChainMetadata_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_places_chain_metadata.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackPlaces: Array<RadarPlace>? = null
        val chainMetadata = mapOf("orderActive" to "true")

        Radar.searchPlaces(1000, arrayOf("walmart"), chainMetadata, null, null, null, 100) { status, location, places ->
            callbackStatus = status
            callbackLocation = location
            callbackPlaces = places
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertPlacesOk(callbackPlaces)
        assertEquals(chainMetadata["orderActive"], callbackPlaces!!.first()!!.chain!!.metadata!!["orderActive"])
    }

    @Test
    fun test_Radar_searchPlaces_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_places.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackPlaces: Array<RadarPlace>? = null

        Radar.searchPlaces(mockLocation, 1000, arrayOf("walmart"), null, null, null, null, 100) { status, location, places ->
            callbackStatus = status
            callbackLocation = location
            callbackPlaces = places
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertPlacesOk(callbackPlaces)
    }

    @Test
    fun test_Radar_searchGeofences_errorPermissions() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        val metadata = JSONObject()
        metadata.put("foo", "bar")

        Radar.searchGeofences(1000, arrayOf("store"), metadata, 100) { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, callbackStatus)
    }

    @Test
    fun test_Radar_searchGeofences_errorLocation() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        val metadata = JSONObject()
        metadata.put("foo", "bar")

        Radar.searchGeofences(1000, arrayOf("store"), metadata, 100) { status, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, callbackStatus)
    }

    @Test
    fun test_Radar_searchGeofences_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_geofences.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackGeofences: Array<RadarGeofence>? = null

        val metadata = JSONObject()
        metadata.put("foo", "bar")

        Radar.searchGeofences(1000, arrayOf("store"), metadata, 100) { status, location, geofences ->
            callbackStatus = status
            callbackLocation = location
            callbackGeofences = geofences
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertGeofencesOk(callbackGeofences)

        // test that a geofence.toJson has a radius and geometryCenter
        val geofence = callbackGeofences!!.first()
        val geofenceJson = geofence.toJson()
        assertNotNull(geofenceJson)
        assertTrue(geofenceJson.has("geometryRadius"))
        assertTrue(geofenceJson.has("geometryCenter"))

        assertTrue(geofenceJson.has("operatingHours"))
    }

    @Test
    fun test_Radar_searchGeofences_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_geofences.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackLocation: Location? = null
        var callbackGeofences: Array<RadarGeofence>? = null

        Radar.searchGeofences(mockLocation, 1000, arrayOf("store"), null, 100) { status, location, geofences ->
            callbackStatus = status
            callbackLocation = location
            callbackGeofences = geofences
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(mockLocation, callbackLocation)
        assertGeofencesOk(callbackGeofences)
    }

    @Test
    fun test_Radar_autocomplete_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete.json")

        val near = Location("RadarSDK")
        near.latitude = 40.78382
        near.longitude = -73.97536

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.autocomplete("brooklyn roasting", near, null, 10, null) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertAddressesOk(callbackAddresses)
    }

    private fun mockValidateAddressResponse() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = JSONObject()
            .put("address", JSONObject().put("number", "841").put("street", "Broadway").put("postalCode", "10003"))
            .put("result", JSONObject().put("verificationStatus", "verified"))
    }

    private fun assertValidateAddressPostsToMainThread(validate: (Radar.RadarValidateAddressCallback) -> Unit) {
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddress: RadarAddress? = null
        var callbackVerificationStatus: Radar.RadarAddressVerificationStatus? = null

        validate(
            object : Radar.RadarValidateAddressCallback {
                override fun onComplete(
                    status: Radar.RadarStatus,
                    address: RadarAddress?,
                    verificationStatus: Radar.RadarAddressVerificationStatus?
                ) {
                    assertEquals(Looper.getMainLooper(), Looper.myLooper())
                    callbackStatus = status
                    callbackAddress = address
                    callbackVerificationStatus = verificationStatus
                }
            }
        )

        // The result is posted to the main thread, so it isn't delivered until the looper runs
        assertNull(callbackStatus)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals("841", callbackAddress?.number)
        assertEquals(Radar.RadarAddressVerificationStatus.VERIFIED, callbackVerificationStatus)
    }

    @Test
    fun test_Radar_validateAddress_street_success() {
        mockValidateAddressResponse()

        assertValidateAddressPostsToMainThread { callback ->
            Radar.validateAddress(
                street = "Broadway",
                number = "841",
                city = "New York",
                stateCode = "NY",
                postalCode = "10003",
                countryCode = "US",
                callback = callback
            )
        }

        val path = apiHelperMock.lastCapturedPath!!
        assertTrue(path, path.contains("street=Broadway"))
        assertFalse(path, path.contains("addressLabel"))
    }

    @Test
    fun test_Radar_validateAddress_addressLabel_success() {
        mockValidateAddressResponse()

        assertValidateAddressPostsToMainThread { callback ->
            Radar.validateAddress(
                addressLabel = "841 Broadway",
                unit = "4",
                city = "New York",
                stateCode = "NY",
                postalCode = "10003",
                countryCode = "US",
                callback = callback
            )
        }

        val path = apiHelperMock.lastCapturedPath!!
        assertTrue(path, path.contains("addressLabel=841%20Broadway"))
        assertTrue(path, path.contains("unit=4"))
        assertFalse(path, path.contains("street="))
    }

    @Test
    @Suppress("DEPRECATION")
    fun test_Radar_validateAddress_address_sendsStreetAndNumber() {
        mockValidateAddressResponse()
        val address = RadarAddress(
            coordinate = RadarCoordinate(.0, .0),
            city = "New York",
            stateCode = "NY",
            postalCode = "10003",
            countryCode = "US",
            street = "Broadway",
            number = "841",
            addressLabel = "841 Broadway"
        )

        assertValidateAddressPostsToMainThread { callback -> Radar.validateAddress(address, callback) }

        val path = apiHelperMock.lastCapturedPath!!
        assertTrue(path, path.contains("street=Broadway"))
        assertFalse(path, path.contains("addressLabel"))
    }

    @Test
    fun test_Radar_validateAddress_emptyField_badRequest() {
        var callbackStatus: Radar.RadarStatus? = null

        Radar.validateAddress(
            addressLabel = "",
            city = "New York",
            stateCode = "NY",
            postalCode = "10003",
            countryCode = "US"
        ) { status, _, _ ->
            callbackStatus = status
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(Radar.RadarStatus.ERROR_BAD_REQUEST, callbackStatus)
        assertNull(apiHelperMock.lastCapturedPath)
    }

    @Test
    fun test_RadarAutocompleteSession_mintsDistinctTokens() {
        val first = RadarAutocompleteSession()
        val second = RadarAutocompleteSession()

        // a developer wiring a second address field instantiates a second session; the two must
        // not share the server's snapshot window
        assertTrue(first.sessionToken.isNotEmpty())
        assertNotEquals(first.sessionToken, second.sessionToken)
    }

    @Test
    fun test_RadarAutocompleteSession_sendsItsOwnTokenOnEveryCall() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")
        apiHelperMock.clearCapturedParams()

        // wrapper SDKs rebuild a session from a token they hold; a second address field mints its own
        val token = "4b1a1a1e-0b0b-4b0b-8b0b-0b0b0b0b0b0b"
        val billing = RadarAutocompleteSession(token)
        val shipping = RadarAutocompleteSession()

        autocompleteAddresses(billing, "brook")
        autocompleteAddresses(shipping)
        autocompleteAddresses(billing, "brooklyn roasting")

        assertEquals(
            listOf(token, shipping.sessionToken, token),
            apiHelperMock.capturedPaths.map { sessionTokenFromPath(it) }
        )
    }

    @Test
    fun test_RadarAutocompleteSession_fromToken_rejectsNonUuid() {
        for (token in listOf("not-a-uuid", "1-1-1-1-1", "", "4b1a1a1e0b0b4b0b8b0b0b0b0b0b0b0b")) {
            assertThrows(IllegalArgumentException::class.java) {
                RadarAutocompleteSession(token)
            }
        }
    }

    @Test
    fun test_RadarAutocompleteSession_autocomplete_parsesResultId() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")

        val addresses = autocompleteAddresses(RadarAutocompleteSession())

        assertEquals(AUTOCOMPLETE_RESULT_ID, addresses?.first()?.resultId)
        // the handle must survive a round trip through JSON, which cross-platform SDKs rely on
        assertEquals(AUTOCOMPLETE_RESULT_ID, addresses?.first()?.toJson()?.optString("resultId"))
    }

    @Test
    fun test_Radar_autocomplete_static_sendsNoSessionTokenAndResultsHaveNoHandle() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete.json")

        val latch = CountDownLatch(1)
        var callbackAddresses: Array<RadarAddress>? = null

        // the static overloads predate selection reporting and must stay byte-identical on the wire
        Radar.autocomplete("brooklyn roasting", null, null, 10, null) { _, addresses ->
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertFalse(apiHelperMock.lastCapturedPath!!.contains("sessionToken"))
        // the request opened no session, so the server stamps no handle on its results
        assertAddressesOk(callbackAddresses)
        assertNull(callbackAddresses?.first()?.resultId)
    }

    @Test
    fun test_RadarAutocompleteSession_select_postsOnlyTheHandle() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")

        val session = RadarAutocompleteSession()
        val address = autocompleteAddresses(session)?.firstOrNull()
        assertNotNull(address)

        // the endpoint replies 204 with no body unless the project enriches addresses
        apiHelperMock.mockResponse = null
        apiHelperMock.clearCapturedParams()

        val (status, selected) = select(session, address!!)

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertNull(selected)
        assertEquals("POST", apiHelperMock.lastCapturedMethod)
        assertEquals("v1/search/autocomplete/select", apiHelperMock.lastCapturedPath)

        val params = apiHelperMock.lastCapturedParams
        assertNotNull(params)
        assertEquals(AUTOCOMPLETE_RESULT_ID, params?.optString("resultId"))
        // the handle is the only thing reported: no session token, request id, or index
        assertEquals(1, params?.length())
    }

    @Test
    fun test_RadarAutocompleteSession_select_withoutCallback_stillReports() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")

        val session = RadarAutocompleteSession()
        val address = autocompleteAddresses(session)?.firstOrNull()
        assertNotNull(address)

        apiHelperMock.mockResponse = null
        apiHelperMock.clearCapturedParams()

        session.select(address!!)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals("v1/search/autocomplete/select", apiHelperMock.lastCapturedPath)
        assertEquals(AUTOCOMPLETE_RESULT_ID, apiHelperMock.lastCapturedParams?.optString("resultId"))
    }

    @Test
    fun test_RadarAutocompleteSession_select_surfacesEnrichedAddress() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")

        val session = RadarAutocompleteSession()
        val address = autocompleteAddresses(session)?.firstOrNull()

        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_select.json")

        val (status, selected) = select(session, address!!)

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertNotNull(selected)
        assertEquals("123 Main St, New York, NY 10001 US", selected?.formattedAddress)

        // the enrichment payload is the whole reason a 200 exists; it must reach the caller intact
        val locationDetails = selected?.locationDetails
        assertNotNull(locationDetails)
        assertEquals("unknown", locationDetails?.usage)
        assertEquals("unknown", locationDetails?.dwelling)
        assertEquals(0, locationDetails?.grounds?.size)
        assertEquals(0, locationDetails?.places?.size)
    }

    @Test
    fun test_RadarAutocompleteSession_select_surfacesGroundsAndPlaces() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")

        val session = RadarAutocompleteSession()
        val address = autocompleteAddresses(session)?.firstOrNull()

        apiHelperMock.mockResponse = JSONObject(
            """
            {
              "meta": { "code": 200 },
              "address": {
                "formattedAddress": "20 Jay St, Brooklyn, NY 11201 US",
                "locationDetails": {
                  "usage": "nonResidential",
                  "dwelling": "n/a",
                  "grounds": ["campus"],
                  "places": [{ "name": "Brooklyn Roasting Company", "categories": ["food-beverage", "cafe"] }]
                }
              }
            }
            """
        )

        val (status, selected) = select(session, address!!)

        assertEquals(Radar.RadarStatus.SUCCESS, status)

        val locationDetails = selected?.locationDetails
        assertEquals("nonResidential", locationDetails?.usage)
        assertEquals("n/a", locationDetails?.dwelling)
        assertEquals(listOf("campus"), locationDetails?.grounds?.toList())

        val place = locationDetails?.places?.firstOrNull()
        assertNotNull(place)
        assertEquals("Brooklyn Roasting Company", place?.name)
        assertEquals(listOf("food-beverage", "cafe"), place?.categories?.toList())
    }

    @Test
    fun test_RadarAutocompleteSession_select_noHandle_doesNotRequest() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete.json")

        // results from a static autocomplete carry no handle, so they are not reportable
        val session = RadarAutocompleteSession()
        val address = RadarAddress.fromJson(apiHelperMock.mockResponse?.optJSONArray("addresses"))?.first()
        assertNotNull(address)
        assertNull(address?.resultId)

        apiHelperMock.clearCapturedParams()

        val (status, selected) = select(session, address!!)

        assertEquals(Radar.RadarStatus.ERROR_BAD_REQUEST, status)
        assertNull(selected)
        assertTrue(apiHelperMock.capturedPaths.isEmpty())
    }

    @Test
    fun test_RadarAutocompleteSession_select_error() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/search_autocomplete_session.json")

        val session = RadarAutocompleteSession()
        val address = autocompleteAddresses(session)?.firstOrNull()

        // an expired session is rejected; the status surfaces instead of throwing
        apiHelperMock.mockStatus = Radar.RadarStatus.ERROR_BAD_REQUEST
        apiHelperMock.mockResponse = null

        val (status, selected) = select(session, address!!)

        assertEquals(Radar.RadarStatus.ERROR_BAD_REQUEST, status)
        assertNull(selected)
    }

    @Test
    fun test_Radar_geocode_error() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.ERROR_SERVER

        val query = "20 jay street brooklyn"

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.geocode(query) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_SERVER, callbackStatus)
        assertNull(callbackAddresses)
    }

    @Test
    fun test_Radar_geocode_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/geocode.json")

        val query = "20 jay street brooklyn"

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.geocode(query) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertAddressesOk(callbackAddresses)
    }

    @Test
    fun test_Radar_reverseGeocode_errorPermissions() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, callbackStatus)
        assertNull(callbackAddresses)
    }

    @Test
    fun test_Radar_reverseGeocode_errorLocation() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, callbackStatus)
        assertNull(callbackAddresses)
    }

    @Test
    fun test_Radar_reverseGeocode_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        locationClientMock.mockLocation = null

        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/geocode.json")

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertAddressesOk(callbackAddresses)
    }

    @Test
    fun test_Radar_reverseGeocode_location_error() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.ERROR_SERVER

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode(mockLocation) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_SERVER, callbackStatus)
        assertNull(callbackAddresses)
    }

    @Test
    fun test_Radar_reverseGeocode_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/geocode.json")

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode(mockLocation) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertAddressesOk(callbackAddresses)

        // Add timezone verification
        val address = callbackAddresses?.get(0)
        assertNotNull(address?.timeZone)
        assertEquals("America/New_York", address?.timeZone?.id)
        assertEquals("Eastern Standard Time", address?.timeZone?.name)
        assertEquals("EST", address?.timeZone?.code)
        assertEquals(-18000, address?.timeZone?.utcOffset)
        assertEquals(0, address?.timeZone?.dstOffset)

        // Test the Date object
        val timeZoneDate = address?.timeZone?.currentTime
        assertNotNull(timeZoneDate)
        // January 21, 2025 12:19:23 EST
        val expectedTime = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
            set(2025, Calendar.JANUARY, 21, 12, 19, 23)
            set(Calendar.MILLISECOND, 0)
        }.time
        assertEquals(expectedTime, timeZoneDate)

        // Test the formatted string representation
        val timeZoneJson = address?.timeZone?.toJson()
        val formattedTime = timeZoneJson?.optString("currentTime")
        assertNotNull(formattedTime)
        assertTrue(
            "NYC time should end with -05:00 offset but was: $formattedTime",
            formattedTime != null && formattedTime.toString().endsWith("-05:00")
        )
    }

    @Test
    fun test_Radar_reverseGeocode_london_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/geocode_london.json")

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 51.5074
        mockLocation.longitude = -0.1278

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode(mockLocation) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Add timezone verification
        val address = callbackAddresses?.get(0)
        assertNotNull(address?.timeZone)
        assertEquals("Europe/London", address?.timeZone?.id)
        assertEquals("Greenwich Mean Time", address?.timeZone?.name)
        assertEquals("GMT", address?.timeZone?.code)
        assertEquals(0, address?.timeZone?.utcOffset)
        assertEquals(0, address?.timeZone?.dstOffset)

        // Test the Date object
        val timeZoneDate = address?.timeZone?.currentTime
        assertNotNull(timeZoneDate)
        // January 21, 2025 17:22:19 UTC
        val expectedTime = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2025, Calendar.JANUARY, 21, 17, 22, 19)
            set(Calendar.MILLISECOND, 0)
        }.time
        assertEquals(expectedTime, timeZoneDate)

        // Test the formatted string representation
        val timeZoneJson = address?.timeZone?.toJson()
        val formattedTime = timeZoneJson?.optString("currentTime")
        assertNotNull(formattedTime)
        assertTrue(
            "London time should end with Z but was: $formattedTime",
            formattedTime != null && formattedTime.toString().endsWith("Z")
        )
    }

    @Test
    fun test_Radar_reverseGeocode_darwin_location_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/geocode_darwin.json")

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = -12.463872
        mockLocation.longitude = 130.844064

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddresses: Array<RadarAddress>? = null

        Radar.reverseGeocode(mockLocation) { status, addresses ->
            callbackStatus = status
            callbackAddresses = addresses
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Add timezone verification
        val address = callbackAddresses?.get(0)
        assertNotNull(address?.timeZone)
        assertEquals("Australia/Darwin", address?.timeZone?.id)
        assertEquals("Australian Central Standard Time", address?.timeZone?.name)
        assertEquals("ACST", address?.timeZone?.code)
        assertEquals(34200, address?.timeZone?.utcOffset)
        assertEquals(0, address?.timeZone?.dstOffset)

        // Test the Date object
        val timeZoneDate = address?.timeZone?.currentTime
        assertNotNull(timeZoneDate)
        // January 22, 2025 04:17:35 ACST (+09:30)
        val expectedTime = Calendar.getInstance(TimeZone.getTimeZone("Australia/Darwin")).apply {
            set(2025, Calendar.JANUARY, 22, 4, 17, 35)
            set(Calendar.MILLISECOND, 0)
        }.time
        assertEquals(expectedTime, timeZoneDate)

        // Test the formatted string representation
        val timeZoneJson = address?.timeZone?.toJson()
        val formattedTime = timeZoneJson?.optString("currentTime")
        assertNotNull(formattedTime)
        assertTrue(
            "Darwin time should end with +09:30 but was: $formattedTime",
            formattedTime != null && formattedTime.toString().endsWith("+09:30")
        )
    }

    @Test
    fun test_Radar_ipGeocode_error() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.ERROR_SERVER

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddress: RadarAddress? = null
        var callbackProxy = false

        Radar.ipGeocode { status, address, proxy, _ ->
            callbackStatus = status
            callbackAddress = address
            callbackProxy = proxy
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_SERVER, callbackStatus)
        assertNull(callbackAddress)
        assertFalse(callbackProxy)
    }

    @Test
    fun test_Radar_ipGeocode_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/geocode_ip.json")

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackAddress: RadarAddress? = null
        var callbackProxy = false

        Radar.ipGeocode { status, address, proxy, _ ->
            callbackStatus = status
            callbackAddress = address
            callbackProxy = proxy
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertAddressOk(callbackAddress)
        assertNotNull(callbackAddress?.dma)
        assertNotNull(callbackAddress?.dmaCode)
        assertTrue(callbackProxy)
    }

    @Test
    fun test_Radar_ipGeocode_onComplete_receives_throwable() {
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.mockStatus = Radar.RadarStatus.ERROR_NETWORK
        val mockException = java.io.IOException("simulated network failure")
        apiHelperMock.mockThrowable = mockException

        val latch = CountDownLatch(1)

        var callbackStatus: Radar.RadarStatus? = null
        var callbackThrowable: Throwable? = null

        Radar.ipGeocode { status, _, _, throwable ->
            callbackStatus = status
            callbackThrowable = throwable
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_NETWORK, callbackStatus)
        assertEquals(mockException, callbackThrowable)
    }

    @Test
    fun test_Radar_getDistance_success() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/route_distance.json")

        val destination = Location("RadarSDK")
        destination.latitude = 40.70390
        destination.longitude = -73.98670

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackRoutes: RadarRoutes? = null

        Radar.getDistance(destination, EnumSet.of(Radar.RadarRouteMode.FOOT, Radar.RadarRouteMode.CAR), Radar.RadarRouteUnits.IMPERIAL) { status, routes ->
            callbackStatus = status
            callbackRoutes = routes
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertRoutesOk(callbackRoutes)
    }

    @Test
    fun test_Radar_trackingOptionsRemote_success() {
        RadarSettings.setRemoteTrackingOptions(context, RadarTrackingOptions.RESPONSIVE)
        assertEquals(RadarTrackingOptions.RESPONSIVE, RadarSettings.getRemoteTrackingOptions(context))

        RadarSettings.setTrackingOptions(context, RadarTrackingOptions.CONTINUOUS)
        assertEquals(RadarTrackingOptions.CONTINUOUS, RadarSettings.getTrackingOptions(context))
        assertEquals(RadarTrackingOptions.RESPONSIVE, RadarSettings.getRemoteTrackingOptions(context))

        RadarSettings.removeRemoteTrackingOptions(context)
        assertEquals(RadarTrackingOptions.CONTINUOUS, RadarSettings.getTrackingOptions(context))
    }

    private fun setUpLogConversionTest() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        val trackPath = "v1/track"
        apiHelperMock.addMockResponse(trackPath, RadarTestUtils.jsonObjectFromResource("/track.json")!!)
        val eventsPath = "v1/events"
        apiHelperMock.addMockResponse(eventsPath, RadarTestUtils.jsonObjectFromResource("/conversion_event.json")!!)
    }

    @Test
    fun test_Radar_logConversionWithBlock_success() {
        setUpLogConversionTest()

        val conversionType = "test_event" // has to match the property in the conversion_event.json file!
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackEvent: RadarEvent? = null
        val metadata = JSONObject()
        metadata.put("foo", "bar")

        Radar.logConversion(conversionType, metadata) { status, event ->
            callbackStatus = status
            callbackEvent = event

            val conversionMetadata = event?.metadata
            assertNotNull(conversionMetadata)
            assertEquals("bar", conversionMetadata!!.get("foo"))

            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertConversionEvent(callbackEvent, conversionType, metadata)
    }

    @Test
    fun test_Radar_logConversionWithRevenueAndBlock_success() {
        setUpLogConversionTest()

        val conversionType = "test_event" // has to match the property in the conversion_event.json file!
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackEvent: RadarEvent? = null
        val revenue = 0.2
        val metadata = JSONObject()
        metadata.put("foo", "bar")

        Radar.logConversion(conversionType, revenue, metadata) { status, event ->
            callbackStatus = status
            callbackEvent = event

            val conversionMetadata = event?.metadata
            assertNotNull(conversionMetadata)
            assertEquals("bar", conversionMetadata!!.get("foo"))
            assertEquals(revenue, conversionMetadata!!.get("revenue"))

            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertConversionEvent(callbackEvent, conversionType, metadata)
    }

    @Test
    fun test_Radar_logConversion_documentedResponse_hasNoLocation() {
        setUpLogConversionTest()
        // The documented response of POST /v1/events has no location and no actualCreatedAt.
        apiHelperMock.addMockResponse(
            "v1/events",
            RadarTestUtils.jsonObjectFromResource("/conversion_event_documented.json")!!
        )

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackEvent: RadarEvent? = null

        Radar.logConversion("test_event", JSONObject()) { status, event ->
            callbackStatus = status
            callbackEvent = event
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals(RadarEvent.RadarEventType.CONVERSION, callbackEvent?.type)
        assertEquals("test_event", callbackEvent?.conversionName)
        assertNull(callbackEvent?.location)
        assertNull(callbackEvent?.actualCreatedAt)
    }

    @Test
    fun test_Radar_logConversion_malformedLocation_returnsServerError() {
        setUpLogConversionTest()
        val response = RadarTestUtils.jsonObjectFromResource("/conversion_event_documented.json")!!
        response.getJSONObject("event").put("location", JSONObject())
        apiHelperMock.addMockResponse("v1/events", response)

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        var callbackEvent: RadarEvent? = null

        Radar.logConversion("test_event", JSONObject()) { status, event ->
            callbackStatus = status
            callbackEvent = event
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.ERROR_SERVER, callbackStatus)
        assertNull(callbackEvent)
    }

    private fun assertConversionEvent(
        event: RadarEvent?,
        conversionType: String,
        metadata: JSONObject
    ) {
        assertNotNull(event)
        assertEquals(conversionType, event!!.conversionName)
        assertNotNull(event!!.conversionName)

        val returnedMetadata = event!!.metadata
        assertNotNull(returnedMetadata)
        assertEquals(metadata.get("foo"), returnedMetadata!!["foo"])
    }

    private fun getTestTripOptions(): RadarTripOptions {
        val tripOptions = RadarTripOptions("tripExternalId")
        tripOptions.metadata = JSONObject(mapOf("foo" to "bar", "baz" to true, "qux" to 1))
        tripOptions.destinationGeofenceTag = "tripDestinationGeofenceTag"
        tripOptions.destinationGeofenceExternalId = "tripDestinationGeofenceExternalId"
        tripOptions.mode = Radar.RadarRouteMode.FOOT

        return tripOptions
    }

    private fun tripWithLegsResponse(): JSONObject? = RadarTestUtils.jsonObjectFromResource("/trip_with_legs.json")

    private fun trackResponseWithTrackingOptions(options: RadarTrackingOptions): JSONObject = RadarTestUtils.jsonObjectFromResource("/track.json")!!.apply {
        getJSONObject("meta").put("trackingOptions", options.toJson())
    }

    @Test
    fun test_Radar_setSdkConfiguration() {
        val sdkConfiguration = RadarSdkConfiguration(1, false, false, false, false, false, Radar.RadarLogLevel.WARNING, true, true, true)

        RadarSettings.setUserDebug(context, false)
        RadarSettings.setSdkConfiguration(context, sdkConfiguration)

        assertEquals(Radar.RadarLogLevel.WARNING, RadarSettings.getLogLevel(context))

        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/get_config_response.json")

        val latch = CountDownLatch(1)

        Radar.apiClient.getConfig(
            usage = "sdkConfigUpdate",
            verified = false,
            callback = object : RadarApiClient.RadarGetConfigApiCallback {
                override fun onComplete(status: Radar.RadarStatus, config: RadarConfig?) {
                    if (config != null) {
                        RadarSettings.setSdkConfiguration(context, config.meta.sdkConfiguration)
                    }

                    assertEquals(RadarSettings.getLogLevel(context), Radar.RadarLogLevel.INFO)

                    latch.countDown()
                }
            }
        )

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        Radar.setLogLevel(Radar.RadarLogLevel.DEBUG)
        val clientSdkConfiguration = RadarSettings.getClientSdkConfiguration(context)
        val logLevel = Radar.RadarLogLevel.valueOf(clientSdkConfiguration.get("logLevel").toString().uppercase())
        assertEquals(Radar.RadarLogLevel.DEBUG, logLevel)

        val savedSdkConfiguration = RadarSettings.getSdkConfiguration(context)
        assertEquals(Radar.RadarLogLevel.INFO, savedSdkConfiguration?.logLevel)
        assertEquals(true, savedSdkConfiguration?.startTrackingOnInitialize)
        assertEquals(true, savedSdkConfiguration?.trackOnceOnAppOpen)
    }

    @Test
    fun test_Radar_setTags() {
        // Set tags
        val tags = arrayOf("premium", "beta_user", "vip")
        Radar.setTags(tags)

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(3, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("premium"))
        assertTrue(retrievedTags.contains("beta_user"))
        assertTrue(retrievedTags.contains("vip"))

        // Clean up
        Radar.removeTags(tags)
    }

    @Test
    fun test_Radar_setTags_replaces_existing() {
        // Add initial tags
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Set new tags (should replace existing ones)
        Radar.setTags(arrayOf("vip", "admin"))

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(2, retrievedTags!!.size)
        assertTrue(retrievedTags.contains("vip"))
        assertTrue(retrievedTags.contains("admin"))
        assertFalse(retrievedTags.contains("premium"))
        assertFalse(retrievedTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("vip", "admin"))
    }

    @Test
    fun test_Radar_setTags_empty_array() {
        // Add some tags first
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Set empty array (should clear all tags)
        Radar.setTags(arrayOf())

        val retrievedTags = Radar.getTags()
        assertNull(retrievedTags)
    }

    @Test
    fun test_Radar_setTags_null_array() {
        // Add some tags first
        Radar.addTags(arrayOf("premium", "beta_user"))

        // Set null array (should clear all tags)
        Radar.setTags(arrayOf<String>())

        val retrievedTags = Radar.getTags()
        assertNull(retrievedTags)
    }

    @Test
    fun test_Radar_setTags_duplicates() {
        // Set tags with duplicates
        Radar.setTags(arrayOf("premium", "premium", "beta_user"))

        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(2, retrievedTags!!.size) // Duplicates should be removed
        assertTrue(retrievedTags.contains("premium"))
        assertTrue(retrievedTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_Radar_setTags_persistence() {
        // Set tags
        Radar.setTags(arrayOf("premium", "beta_user"))

        // Verify they are stored
        val retrievedTags = Radar.getTags()
        assertNotNull(retrievedTags)
        assertEquals(2, retrievedTags!!.size)

        // Verify they are stored in RadarSettings directly
        val settingsTags = RadarSettings.getTags(context)
        assertNotNull(settingsTags)
        assertEquals(2, settingsTags!!.size)
        assertTrue(settingsTags.contains("premium"))
        assertTrue(settingsTags.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_Radar_setTags_included_in_track_request() {
        // Set up location permissions and mock location
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        // Set up mock response
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.mockResponse = RadarTestUtils.jsonObjectFromResource("/track.json")

        // Set tags
        Radar.setTags(arrayOf("premium", "beta_user"))

        // Clear captured parameters
        apiHelperMock.clearCapturedParams()

        // Track location
        // Perform track request
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackOnce { status, _, _, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        // Verify the request was successful
        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)

        // Verify the track request was made
        assertEquals("POST", apiHelperMock.lastCapturedMethod)
        assertEquals("v1/track", apiHelperMock.lastCapturedPath)

        // Verify user tags were NOT included in the request
        val capturedParams = apiHelperMock.lastCapturedParams
        assertNotNull(capturedParams)

        val userTagsArray = capturedParams!!.optJSONArray("userTags")
        assertNotNull(userTagsArray)
        assertEquals(2, userTagsArray!!.length())

        val userTagsList = mutableListOf<String>()
        for (i in 0 until userTagsArray.length()) {
            userTagsList.add(userTagsArray.getString(i))
        }

        assertTrue(userTagsList.contains("premium"))
        assertTrue(userTagsList.contains("beta_user"))

        // Clean up
        Radar.removeTags(arrayOf("premium", "beta_user"))
    }

    @Test
    fun test_isoStringToDate() {
        val date1 = RadarUtils.isoStringToDate("2026-03-24T07:17:13.132+02:00")
        val date2 = RadarUtils.isoStringToDate("2026-03-24T05:17:13.132Z")
        val date3 = RadarUtils.isoStringToDate("2026-03-24T00:17:13-05:00")
        val date4 = RadarUtils.isoStringToDate("2026-03-24T05:17:13Z")

        assertNotNull(date1)
        assertNotNull(date2)
        assertNotNull(date3)
        assertNotNull(date4)

        assertEquals(date1?.time, date2?.time)
        assertEquals(date3?.time, date4?.time)
    }

    @Test
    fun test_Radar_trackVerified_includesExpectedAddress() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.queueMockResponses(
            "v1/config",
            listOf(RadarTestUtils.jsonObjectFromResource("/get_config_response.json"))
        )
        apiHelperMock.addMockResponse("v1/track", RadarTestUtils.jsonObjectFromResource("/track.json")!!)

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation

        val expectedAddress = "841 Broadway, New York, NY 10003"
        Radar.setExpectedAddress(expectedAddress)

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackVerified { status, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals("v1/track", apiHelperMock.lastCapturedPath)
        assertTrue(apiHelperMock.lastCapturedVerified)

        val params = JSONObject(fraudMock.lastHandle!!.sealOptions.single()["body"] as String)
        assertEquals(expectedAddress, params.getString("expectedAddress"))
        assertFalse(params.has("fraudPayload"))
        assertEquals(fraudMock.mockPayload, apiHelperMock.lastCapturedParams!!.toString())

        Radar.setExpectedAddress(null)
    }

    private fun mockTrackVerifiedSuccess() {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.queueMockResponses(
            "v1/config",
            listOf(RadarTestUtils.jsonObjectFromResource("/get_config_response.json"))
        )
        apiHelperMock.addMockResponse("v1/track", RadarTestUtils.jsonObjectFromResource("/track.json")!!)

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
    }

    private fun lastTrackVerifiedBody(): JSONObject = JSONObject(fraudMock.lastHandle!!.sealOptions.single()["body"] as String)

    @Test
    fun test_Radar_trackVerified_options_sendsReasonAndTransactionId() {
        mockTrackVerifiedSuccess()

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        Radar.trackVerified(
            RadarTrackVerifiedOptions(reason = "options reason", transactionId = "options-tx"),
            object : Radar.RadarTrackVerifiedCallback {
                override fun onComplete(status: Radar.RadarStatus, token: RadarVerifiedLocationToken?) {
                    callbackStatus = status
                    latch.countDown()
                }
            }
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        assertEquals("v1/track", apiHelperMock.lastCapturedPath)
        assertTrue(apiHelperMock.lastCapturedVerified)
        val params = lastTrackVerifiedBody()
        assertEquals("options reason", params.getString("reason"))
        assertEquals("options-tx", params.getString("transactionId"))
    }

    @Test
    fun test_Radar_trackVerified_optionsBlock_sendsReasonAndTransactionId() {
        mockTrackVerifiedSuccess()

        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        val options = RadarTrackVerifiedOptions.builder()
            .reason("builder reason")
            .transactionId("builder-tx")
            .build()
        Radar.trackVerified(options) { status, _ ->
            callbackStatus = status
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

        assertEquals(Radar.RadarStatus.SUCCESS, callbackStatus)
        val params = lastTrackVerifiedBody()
        assertEquals("builder reason", params.getString("reason"))
        assertEquals("builder-tx", params.getString("transactionId"))
    }

    /** A JWS track response with a token, which an IP-only check needs. */
    private fun trackResponseWithToken(): JSONObject = RadarTestUtils.jsonObjectFromResource("/track.json")!!
        .put("token", "verified-token")
        .put("expiresAt", "2030-01-01T00:00:00.000Z")
        .put("expiresIn", 90)
        .put("passed", true)

    private fun trackVerifiedAndWait(
        options: RadarTrackVerifiedOptions
    ): Pair<Radar.RadarStatus?, RadarVerifiedLocationToken?> {
        val latch = CountDownLatch(1)
        var result: Pair<Radar.RadarStatus?, RadarVerifiedLocationToken?> = null to null
        Radar.trackVerified(options) { status, token ->
            result = status to token
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))
        return result
    }

    @Test
    fun test_Radar_trackVerified_ipLevel_withPermission_runsAPreciseCheck() {
        mockTrackVerifiedSuccess()
        apiHelperMock.addMockResponse("v1/track", trackResponseWithToken())
        locationClientMock.getCurrentLocationCount = 0

        val (status, token) = trackVerifiedAndWait(
            RadarTrackVerifiedOptions(verificationLevel = RadarVerificationLevel.IP)
        )

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertEquals(RadarVerificationLevel.PRECISE, token?.verificationLevel)
        assertTrue(locationClientMock.getCurrentLocationCount > 0)
        assertEquals(40.78382, lastTrackVerifiedBody().getDouble("latitude"), 0.0)
    }

    @Test
    fun test_Radar_trackVerified_ipLevel_withCoarsePermissionOnly_runsAPreciseCheck() {
        mockTrackVerifiedSuccess()
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        permissionsHelperMock.mockCoarseLocationPermissionGranted = true
        apiHelperMock.addMockResponse("v1/track", trackResponseWithToken())

        val (status, _) = trackVerifiedAndWait(
            RadarTrackVerifiedOptions(verificationLevel = RadarVerificationLevel.IP)
        )

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertTrue(lastTrackVerifiedBody().has("latitude"))
    }

    @Test
    fun test_Radar_trackVerified_ipLevel_withoutPermission_runsAnIpOnlyCheck() {
        mockTrackVerifiedSuccess()
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.addMockResponse("v1/track", trackResponseWithToken())
        Radar.clearVerifiedLocationToken()
        locationClientMock.getCurrentLocationCount = 0

        val (status, token) = trackVerifiedAndWait(
            RadarTrackVerifiedOptions(beacons = true, verificationLevel = RadarVerificationLevel.IP)
        )

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertEquals(RadarVerificationLevel.IP, token?.verificationLevel)
        assertEquals("no location request and no prompt", 0, locationClientMock.getCurrentLocationCount)
        assertNull(fraudMock.lastLocation)
        assertFalse(apiHelperMock.capturedPaths.any { it.startsWith("v1/search/beacons") })
        val params = lastTrackVerifiedBody()
        listOf("latitude", "longitude", "accuracy", "locationMetadata").forEach { field ->
            assertFalse("IP-only check must not send $field", params.has(field))
        }
        assertEquals("ip", params.getString("verificationLevel"))

        // The IP token is not cached: with permission now granted, getVerifiedLocationToken runs a new check.
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        apiHelperMock.queueMockResponses(
            "v1/config",
            listOf(RadarTestUtils.jsonObjectFromResource("/get_config_response.json"))
        )
        val tracksBefore = apiHelperMock.capturedPaths.count { it == "v1/track" }
        val latch = CountDownLatch(1)
        Radar.getVerifiedLocationToken { _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))
        assertEquals(tracksBefore + 1, apiHelperMock.capturedPaths.count { it == "v1/track" })
    }

    @Test
    fun test_Radar_trackVerified_ipLevel_withLocationServicesOff_runsAnIpOnlyCheck() {
        mockTrackVerifiedSuccess()
        permissionsHelperMock.mockLocationServicesEnabled = false
        apiHelperMock.addMockResponse("v1/track", trackResponseWithToken())

        val (status, token) = trackVerifiedAndWait(
            RadarTrackVerifiedOptions(verificationLevel = RadarVerificationLevel.IP)
        )

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        assertEquals(RadarVerificationLevel.IP, token?.verificationLevel)
        assertFalse(lastTrackVerifiedBody().has("latitude"))
    }

    @Test
    fun test_Radar_trackVerified_preciseLevel_withoutPermission_failsWithPermissionsError() {
        mockTrackVerifiedSuccess()
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        fraudMock.prepareCount = 0

        val (status, _) = trackVerifiedAndWait(RadarTrackVerifiedOptions())

        assertEquals(Radar.RadarStatus.ERROR_PERMISSIONS, status)
        assertEquals(0, fraudMock.prepareCount)
        assertFalse(apiHelperMock.capturedPaths.contains("v1/track"))
    }

    @Test
    fun test_Radar_trackVerified_defaultOptions_matchNoArgumentCall() {
        mockTrackVerifiedSuccess()

        val latch = CountDownLatch(1)
        Radar.trackVerified(RadarTrackVerifiedOptions()) { _, _ -> latch.countDown() }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))

        val params = lastTrackVerifiedBody()
        assertEquals("manual", params.getString("reason"))
        assertFalse(params.has("transactionId"))
    }

    private fun trackVerifiedAndWait(): Radar.RadarStatus? {
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null
        Radar.trackVerified(false, RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.MEDIUM, "app reason", "transaction-123") { status, _ ->
            callbackStatus = status
            latch.countDown()
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))
        return callbackStatus
    }

    @Test
    fun test_Radar_trackVerified_tracesEachStep() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackVerifiedBeacons()

        assertEquals(Radar.RadarStatus.SUCCESS, trackVerifiedAndWait())

        val spans = uploadedTrace("radar.track_verified")
        assertEquals(setOf("radar.track_verified", "GET /v1/config", "radar.location.get", "radar.fraud.prepare", "POST /v1/track"), spans.keys)
        assertFalse(spans.getValue("radar.fraud.prepare").has("status"))
        val root = spans.getValue("radar.track_verified")
        assertEquals(false, traceAttribute(root, "radar.verified.failover")?.get("boolValue"))
        assertEquals(false, traceAttribute(root, "radar.beacons")?.get("boolValue"))
        assertEquals("precise", traceAttribute(root, "radar.verified.requested_level")?.get("stringValue"))
        assertEquals("precise", traceAttribute(root, "radar.verified.level")?.get("stringValue"))
        spans.values.filter { it.has("parentSpanId") }.forEach { assertEquals(root.getString("spanId"), it.getString("parentSpanId")) }
        assertEquals(
            "00-${root.getString("traceId")}-${spans.getValue("POST /v1/track").getString("spanId")}-01",
            apiHelperMock.capturedHeadersByPath["v1/track"]?.get("traceparent")
        )
        // The app's reason and transaction ID are never recorded.
        spans.values.forEach {
            assertFalse(it.toString().contains("app reason"))
            assertFalse(it.toString().contains("transaction-123"))
        }
    }

    @Test
    fun test_Radar_trackVerified_ipLevel_withoutPermission_tracesAnIpOnlyCheck() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackVerifiedSuccess()
        permissionsHelperMock.mockFineLocationPermissionGranted = false
        apiHelperMock.addMockResponse("v1/track", trackResponseWithToken())

        val (status, _) = trackVerifiedAndWait(
            RadarTrackVerifiedOptions(beacons = true, verificationLevel = RadarVerificationLevel.IP)
        )

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        val spans = uploadedTrace("radar.track_verified")
        assertFalse(spans.containsKey("radar.location.get"))
        val root = spans.getValue("radar.track_verified")
        assertEquals("ip", traceAttribute(root, "radar.verified.requested_level")?.get("stringValue"))
        assertEquals("ip", traceAttribute(root, "radar.verified.level")?.get("stringValue"))
        // desiredAccuracy and beacons have no effect on an IP-only check.
        assertNull(traceAttribute(root, "radar.location.desired_accuracy"))
        assertNull(traceAttribute(root, "radar.beacons"))
    }

    @Test
    fun test_Radar_trackVerified_ipLevel_withPermission_tracesAPreciseCheck() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackVerifiedSuccess()
        apiHelperMock.addMockResponse("v1/track", trackResponseWithToken())

        val (status, _) = trackVerifiedAndWait(
            RadarTrackVerifiedOptions(verificationLevel = RadarVerificationLevel.IP)
        )

        assertEquals(Radar.RadarStatus.SUCCESS, status)
        val root = uploadedTrace("radar.track_verified").getValue("radar.track_verified")
        assertEquals("ip", traceAttribute(root, "radar.verified.requested_level")?.get("stringValue"))
        assertEquals("precise", traceAttribute(root, "radar.verified.level")?.get("stringValue"))
        assertEquals("medium", traceAttribute(root, "radar.location.desired_accuracy")?.get("stringValue"))
        assertEquals(false, traceAttribute(root, "radar.beacons")?.get("boolValue"))
    }

    @Test
    fun test_Radar_trackVerified_failover_tracesBothConfigRequests() {
        // An older SDK saved trackVerifiedAutoFailover in shared preferences. A saved false
        // value must not turn off failover.
        context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE).edit()
            .putBoolean("track_verified_auto_failover", false)
            .commit()
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackVerifiedBeacons()
        apiHelperMock.queueMockResponses(
            "v1/config",
            listOf(JSONObject().put("error", "not a radar response"), RadarTestUtils.jsonObjectFromResource("/get_config_response.json"))
        )

        assertEquals(Radar.RadarStatus.SUCCESS, trackVerifiedAndWait())

        val spans = uploadedTraceSpans("radar.track_verified")
        assertEquals(2, spans.count { it.getString("name") == "GET /v1/config" })
        val root = spans.single { it.getString("name") == "radar.track_verified" }
        assertEquals(true, traceAttribute(root, "radar.verified.failover")?.get("boolValue"))
    }

    @Test
    fun test_Radar_trackVerified_locationFailure_endsTrace() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackVerifiedBeacons()
        locationClientMock.mockLocation = null

        assertEquals(Radar.RadarStatus.ERROR_LOCATION, trackVerifiedAndWait())

        val spans = uploadedTrace("radar.track_verified")
        assertEquals(setOf("radar.track_verified", "GET /v1/config", "radar.location.get"), spans.keys)
        assertEquals("ERROR_LOCATION", traceAttribute(spans.getValue("radar.track_verified"), "error.type")?.get("stringValue"))
    }

    @Test
    fun test_Radar_trackVerified_fraudPreparationFailure_endsFraudSpanWithError() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        mockTrackVerifiedBeacons()
        RadarSDKFraud.shared = object : RadarSDKFraud() {
            override fun prepareFraudPayload(
                context: Context,
                logger: RadarLogger,
                location: Location?,
                googlePlayProjectNumber: Long?,
                callback: (Radar.RadarStatus, RadarPreparedFraudPayload?) -> Unit
            ) {
                callback(Radar.RadarStatus.ERROR_PLUGIN, null)
            }
        }

        assertEquals(Radar.RadarStatus.ERROR_PLUGIN, trackVerifiedAndWait())

        val spans = uploadedTrace("radar.track_verified")
        assertEquals(setOf("radar.track_verified", "GET /v1/config", "radar.location.get", "radar.fraud.prepare"), spans.keys)
        assertEquals("ERROR_PLUGIN", traceAttribute(spans.getValue("radar.fraud.prepare"), "error.type")?.get("stringValue"))
        assertEquals("ERROR_PLUGIN", traceAttribute(spans.getValue("radar.track_verified"), "error.type")?.get("stringValue"))
    }

    @Test
    fun test_Radar_trackVerified_preparationFailuresPreserveStatusAndRejectMissingPayload() {
        for (preparationStatus in listOf(Radar.RadarStatus.ERROR_PLUGIN, Radar.RadarStatus.ERROR_BAD_REQUEST, Radar.RadarStatus.SUCCESS)) {
            mockTrackVerifiedBeacons()
            apiHelperMock.clearCapturedParams()
            RadarSDKFraud.shared = object : RadarSDKFraud() {
                override fun prepareFraudPayload(
                    context: Context,
                    logger: RadarLogger,
                    location: Location?,
                    googlePlayProjectNumber: Long?,
                    callback: (Radar.RadarStatus, RadarPreparedFraudPayload?) -> Unit
                ) {
                    callback(preparationStatus, null)
                }
            }
            val latch = CountDownLatch(1)
            var callbackStatus: Radar.RadarStatus? = null
            Radar.trackVerified { status, token ->
                callbackStatus = status
                assertNull(token)
                latch.countDown()
            }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
            assertTrue(latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS))
            val expected = if (preparationStatus == Radar.RadarStatus.SUCCESS) {
                Radar.RadarStatus.ERROR_BAD_REQUEST
            } else {
                preparationStatus
            }
            assertEquals(expected, callbackStatus)
            assertFalse(apiHelperMock.capturedPaths.contains("v1/track"))
        }
    }

    private fun mockTrackVerifiedBeacons(): Location {
        permissionsHelperMock.mockFineLocationPermissionGranted = true
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.queueMockResponses(
            "v1/config",
            listOf(RadarTestUtils.jsonObjectFromResource("/get_config_response.json"))
        )
        apiHelperMock.addMockResponse("v1/track", RadarTestUtils.jsonObjectFromResource("/track.json")!!)

        val mockLocation = Location("RadarSDK")
        mockLocation.latitude = 40.78382
        mockLocation.longitude = -73.97536
        mockLocation.accuracy = 65f
        mockLocation.time = System.currentTimeMillis()
        locationClientMock.mockLocation = mockLocation
        return mockLocation
    }

    private fun trackVerifiedBeacons(): Radar.RadarStatus? {
        val latch = CountDownLatch(1)
        var callbackStatus: Radar.RadarStatus? = null

        Radar.trackVerified(beacons = true) { status, _ ->
            callbackStatus = status
            latch.countDown()
        }

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        latch.await(LATCH_TIMEOUT, TimeUnit.SECONDS)
        return callbackStatus
    }

    @Test
    fun test_Radar_trackVerified_beacons_usesContinuouslyRangedBeacons() {
        Radar.traceManager!!.overrideSampledForTesting(true)
        val mockLocation = mockTrackVerifiedBeacons()
        val beacon = RadarBeacon(
            uuid = "2f234454-cf6d-4a0f-adf2-f4911ba9ffa6",
            major = "1",
            minor = "2",
            rssi = -60,
            location = RadarCoordinate(mockLocation.latitude, mockLocation.longitude),
            type = RadarBeacon.RadarBeaconType.IBEACON
        )

        val continuousPermissions = RadarPermissionsHelperMock()
        continuousPermissions.mockFineLocationPermissionGranted = true
        continuousPermissions.mockBluetoothPermissionsGranted = true
        val manager = RadarContinuousBeaconManager(context, Radar.logger, continuousPermissions)
        manager.scanner = RadarFakeBeaconScanner()
        manager.isForeground = { true }
        manager.lastLocation = { Location(mockLocation) }
        manager.searchBeacons = { _, completion ->
            completion(RadarContinuousBeaconManager.SearchResult(beacons = listOf(beacon)))
        }
        val originalManager = Radar.continuousBeaconManager
        Radar.continuousBeaconManager = manager

        try {
            manager.start()
            manager.handleRanged(listOf(beacon))
            ShadowLooper.idleMainLooper(RadarContinuousBeaconManager.MIN_SCAN.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            assertTrue(manager.ranging)
            apiHelperMock.clearCapturedParams()

            assertEquals(Radar.RadarStatus.SUCCESS, trackVerifiedBeacons())

            assertEquals("v1/track", apiHelperMock.lastCapturedPath)
            assertFalse(apiHelperMock.capturedPaths.any { it.startsWith("v1/search/beacons") })
            val coreBody = JSONObject(fraudMock.lastHandle!!.sealOptions.single()["body"] as String)
            val trackedBeacons = coreBody.getJSONArray("beacons")
            assertEquals(1, trackedBeacons.length())
            assertEquals("2", trackedBeacons.getJSONObject(0).getString("minor"))

            val spans = uploadedTrace("radar.track_verified")
            assertEquals("continuous", traceAttribute(spans.getValue("radar.track_verified"), "radar.beacon.source")?.get("stringValue"))
            assertFalse(spans.containsKey("GET /v1/search/beacons"))
            assertFalse(spans.containsKey("radar.beacon.range"))
        } finally {
            manager.stop()
            Radar.continuousBeaconManager = originalManager
        }
    }

    @Test
    fun test_Radar_trackVerified_beacons_continuousWarmingUp_fallsBackToOneShot() {
        val mockLocation = mockTrackVerifiedBeacons()
        apiHelperMock.queueMockResponses(
            "v1/search/beacons",
            listOf(JSONObject().put("meta", JSONObject().put("code", 200)).put("beacons", JSONArray()))
        )

        val continuousPermissions = RadarPermissionsHelperMock()
        continuousPermissions.mockFineLocationPermissionGranted = true
        continuousPermissions.mockBluetoothPermissionsGranted = true
        val manager = RadarContinuousBeaconManager(context, Radar.logger, continuousPermissions)
        manager.scanner = RadarFakeBeaconScanner()
        manager.isForeground = { true }
        manager.lastLocation = { Location(mockLocation) }
        manager.searchBeacons = { _, completion ->
            completion(RadarContinuousBeaconManager.SearchResult(uuids = listOf("2f234454-cf6d-4a0f-adf2-f4911ba9ffa6")))
        }
        val originalManager = Radar.continuousBeaconManager
        Radar.continuousBeaconManager = manager

        try {
            manager.start()
            assertTrue(manager.ranging)
            apiHelperMock.clearCapturedParams()

            assertEquals(Radar.RadarStatus.SUCCESS, trackVerifiedBeacons())

            assertTrue(apiHelperMock.capturedPaths.any { it.startsWith("v1/search/beacons") })
            assertEquals("v1/track", apiHelperMock.lastCapturedPath)
        } finally {
            manager.stop()
            Radar.continuousBeaconManager = originalManager
        }
    }

    @Test
    fun test_Radar_trackVerified_beacons_continuousMiss_searchesOnceForBothManagers() {
        val uuid = "2f234454-cf6d-4a0f-adf2-f4911ba9ffa6"
        val mockLocation = mockTrackVerifiedBeacons()
        apiHelperMock.queueMockResponses(
            "v1/search/beacons",
            listOf(
                JSONObject()
                    .put("meta", JSONObject().put("code", 200).put("settings", JSONObject().put("beacons", JSONObject().put("uuids", JSONArray().put(uuid)))))
                    .put("beacons", JSONArray())
            )
        )

        val continuousPermissions = RadarPermissionsHelperMock()
        continuousPermissions.mockFineLocationPermissionGranted = true
        continuousPermissions.mockBluetoothPermissionsGranted = true
        val manager = RadarContinuousBeaconManager(context, Radar.logger, continuousPermissions)
        manager.scanner = RadarFakeBeaconScanner()
        manager.isForeground = { true }
        // The startup search is from about 1km away, so `trackVerified` misses.
        val farAway = Location(mockLocation).apply { latitude += 0.009 }
        manager.lastLocation = { Location(farAway) }
        // Completes only the startup search, leaving any later refresh running.
        val managerSearches = mutableListOf<Location>()
        manager.searchBeacons = { searchFrom, completion ->
            managerSearches.add(searchFrom)
            if (managerSearches.size == 1) {
                completion(RadarContinuousBeaconManager.SearchResult(uuids = listOf("11111111-1111-1111-1111-111111111111")))
            }
        }
        val originalManager = Radar.continuousBeaconManager
        Radar.continuousBeaconManager = manager

        try {
            manager.start()
            assertEquals(1, managerSearches.size)
            apiHelperMock.clearCapturedParams()

            assertEquals(Radar.RadarStatus.SUCCESS, trackVerifiedBeacons())

            assertEquals(1, apiHelperMock.capturedPaths.count { it.startsWith("v1/search/beacons") })
            // The continuous manager never searched from `trackVerified`'s location itself. (Running
            // delayed tasks also fires its 60s refresh, from the last location.)
            assertTrue(managerSearches.none { it.latitude == mockLocation.latitude })
            assertEquals(listOf(uuid), manager.searchResult!!.uuids)
            assertEquals(mockLocation.latitude, manager.searchLocation!!.latitude, 0.0)
        } finally {
            manager.stop()
            Radar.continuousBeaconManager = originalManager
        }
    }

    @Test
    fun test_Radar_trackVerified_beacons_continuousNotStarted_fallsBackToOneShot() {
        mockTrackVerifiedBeacons()
        apiHelperMock.queueMockResponses(
            "v1/search/beacons",
            listOf(JSONObject().put("meta", JSONObject().put("code", 200)).put("beacons", JSONArray()))
        )
        Radar.continuousBeaconManager.stop()
        apiHelperMock.clearCapturedParams()

        assertEquals(Radar.RadarStatus.SUCCESS, trackVerifiedBeacons())

        val searchIndex = apiHelperMock.capturedPaths.indexOfFirst { it.startsWith("v1/search/beacons") }
        val trackIndex = apiHelperMock.capturedPaths.indexOf("v1/track")
        assertTrue(searchIndex >= 0)
        assertTrue(trackIndex > searchIndex)
    }

    private fun handleBeaconEnter() {
        apiHelperMock.mockStatus = Radar.RadarStatus.SUCCESS
        apiHelperMock.addMockResponse("v1/track", RadarTestUtils.jsonObjectFromResource("/track.json")!!)

        val beacon = RadarBeacon(
            _id = "beacon_1",
            uuid = "b9407f30-f5f8-466e-aff9-25556b57fe6d",
            major = "100",
            minor = "1",
            type = RadarBeacon.RadarBeaconType.IBEACON
        )
        Radar.handleBeacons(context, arrayOf(beacon), Radar.RadarLocationSource.BEACON_ENTER)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
    }

    // Radar.locationManager is created once with the first test's context, so beacon tests use one built
    // with this test's context to read the tracking state they set.
    private fun withBeaconLocationManager(tracking: Boolean, block: () -> Unit) {
        val originalLocationManager = Radar.locationManager
        val trackingOptions = RadarSettings.getTrackingOptions(context)
        Radar.locationManager = RadarLocationManager(
            context,
            Radar.apiClient,
            Radar.logger,
            Radar.batteryManager,
            Radar.RadarLocationServicesProvider.GOOGLE,
            permissionsHelperMock
        ).apply { locationClient = locationClientMock }
        try {
            RadarState.setLastLocation(
                context,
                Location("RadarSDK").apply {
                    latitude = 40.78382
                    longitude = -73.97536
                    accuracy = 65f
                    time = System.currentTimeMillis()
                }
            )
            RadarSettings.setTrackingOptions(context, RadarTrackingOptions.CONTINUOUS)
            RadarSettings.setTracking(context, tracking)
            apiHelperMock.clearCapturedParams()

            block()
        } finally {
            Radar.stopTracking()
            RadarSettings.setTrackingOptions(context, trackingOptions)
            Radar.locationManager = originalLocationManager
        }
    }

    @Test
    fun test_Radar_handleBeacons_notTracking_doesNotTrack() = withBeaconLocationManager(tracking = false) {
        handleBeaconEnter()

        assertFalse(apiHelperMock.capturedPaths.contains("v1/track"))
    }

    @Test
    fun test_Radar_handleBeacons_tracking_tracks() = withBeaconLocationManager(tracking = true) {
        handleBeaconEnter()

        assertEquals("v1/track", apiHelperMock.lastCapturedPath)
        assertEquals("BEACON_ENTER", apiHelperMock.lastCapturedParams!!.getString("source"))
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.N_MR1])
class RadarTestOldSDK {
    @Test
    fun test_isoStringToDate() {
        val date1 = RadarUtils.isoStringToDate("2026-03-24T07:17:13.132+02:00")
        val date2 = RadarUtils.isoStringToDate("2026-03-24T05:17:13.132Z")
        val date3 = RadarUtils.isoStringToDate("2026-03-24T00:17:13-05:00")
        val date4 = RadarUtils.isoStringToDate("2026-03-24T05:17:13Z")

        assertNotNull(date1)
        assertNotNull(date2)
        assertNotNull(date3)
        assertNotNull(date4)

        assertEquals(date1?.time, date2?.time)
        assertEquals(date3?.time, date4?.time)
    }
}
