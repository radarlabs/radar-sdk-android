package io.radar.sdk

import android.content.Context
import android.location.Location
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import androidx.annotation.RequiresApi
import io.radar.sdk.Radar.RadarStatus
import io.radar.sdk.model.RadarBeacon
import io.radar.sdk.model.RadarConfig
import io.radar.sdk.model.RadarEvent
import io.radar.sdk.model.RadarGeofence
import io.radar.sdk.model.RadarResponseFormat
import io.radar.sdk.model.RadarUser
import io.radar.sdk.model.RadarVerificationLevel
import io.radar.sdk.model.RadarVerifiedLocationToken
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Enumeration
import org.json.JSONObject

private const val TRACK_VERIFIED_USAGE = "trackVerified"

internal class RadarVerificationManager(
    private val context: Context,
    private val logger: RadarLogger,
    private val revealRiskManager: RadarRevealRiskManager
) {

    var started = false

    private val handler = Handler(this.context.mainLooper)
    private val connectivityManager = this.context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var startedInterval = 0
    private var startedBeacons = false
    private var runnable: Runnable? = null
    private var lastToken: RadarVerifiedLocationToken? = null
    private var lastTokenElapsedRealtime: Long = 0L
    private var lastIPs: String? = null
    private var lastIpChangedDeliveredAtMs: Long = 0L
    private var expectedCountryCode: String? = null
    private var expectedStateCode: String? = null
    private var expectedAddress: String? = null

    // The IP-only check that asked for a precise check (step-up), with the values of that call. The next
    // precise trackVerified call sends previousCheckId only if it has the same user ID, reason, and
    // transaction ID. This is kept in memory only, so it does not survive an app restart.
    private data class StepUpLink(
        val previousCheckId: String,
        val userId: String?,
        val reason: String?,
        val transactionId: String?
    )
    private var stepUpLink: StepUpLink? = null

    // The same checks that RadarLocationManager.getLocation makes before it fails with ERROR_PERMISSIONS.
    private fun canGetLocationWithoutPrompt(): Boolean {
        val permissionsHelper = Radar.locationManager.permissionsHelper
        return permissionsHelper.locationServicesEnabled(context) &&
            (permissionsHelper.fineLocationPermissionGranted(context) || permissionsHelper.coarseLocationPermissionGranted(context))
    }

    private fun matchingPreviousCheckId(reason: String?, transactionId: String?): String? = stepUpLink?.takeIf {
        it.userId == RadarSettings.getUserId(context) && it.reason == reason && it.transactionId == transactionId
    }?.previousCheckId

    // One trackVerified call: what the app asked for, its trace span, and the callback that ends the span.
    private class TrackVerifiedCall(
        val options: RadarTrackVerifiedOptions,
        // True only for the public trackVerified calls. startTrackingVerified and
        // getVerifiedLocationToken do not take part in step-up, so they do not read or change the link.
        val linkStepUp: Boolean,
        val trace: RadarTraceSpan,
        val callback: Radar.RadarTrackVerifiedCallback
    )

    fun trackVerified(
        options: RadarTrackVerifiedOptions = RadarTrackVerifiedOptions(),
        linkStepUp: Boolean = false,
        callback: Radar.RadarTrackVerifiedCallback? = null
    ) {
        val trace = RadarTraceSpan.start("radar.track_verified") {
            requestedVerificationLevel(options.verificationLevel)
            // An IP-level call can run an IP-only check, where these have no effect. Its span gets them only
            // when a precise check runs.
            if (options.verificationLevel == RadarVerificationLevel.PRECISE) {
                desiredAccuracy(options.desiredAccuracy)
                beacons(options.beacons)
            }
            verifiedFailover(false)
            trackContext(context)
        }
        val call = TrackVerifiedCall(options, linkStepUp, trace, trace.endingWith(callback))

        getVerifiedConfig(trace) { status, config, verifiedHost ->
            when {
                status != RadarStatus.SUCCESS || config == null -> complete(call, status)

                options.verificationLevel == RadarVerificationLevel.IP && !canGetLocationWithoutPrompt() ->
                    runIpOnlyCheck(call, config, verifiedHost)

                else -> runPreciseCheck(call, config, verifiedHost)
            }
        }
    }

    /**
     * Gets the verified config. When the primary verified host returns no config, it tries the secondary host once.
     * [then] gets the host that returned the config, or null for the primary host.
     */
    private fun getVerifiedConfig(trace: RadarTraceSpan, then: (RadarStatus, RadarConfig?, String?) -> Unit) {
        Radar.apiClient.getConfig(
            usage = TRACK_VERIFIED_USAGE,
            verified = true,
            callback = object : RadarApiClient.RadarGetConfigApiCallback {
                override fun onComplete(status: RadarStatus, config: RadarConfig?) {
                    if (config != null) {
                        then(status, config, null)
                        return
                    }

                    val secondary = RadarSettings.getDefaultVerifiedHostSecondary()
                    logger.d("trackVerified: no config from the primary verified host, retrying on secondary=$secondary")

                    trace.verifiedFailover(true)
                    Radar.apiClient.getConfig(
                        usage = TRACK_VERIFIED_USAGE,
                        verified = true,
                        verifiedHostOverride = secondary,
                        callback = object : RadarApiClient.RadarGetConfigApiCallback {
                            override fun onComplete(status: RadarStatus, config: RadarConfig?) {
                                then(status, config, secondary)
                            }
                        },
                        parentSpan = trace
                    )
                }
            },
            parentSpan = trace
        )
    }

    // An IP-only check: no location request, no permission prompt, and no beacons.
    private fun runIpOnlyCheck(call: TrackVerifiedCall, config: RadarConfig, verifiedHost: String?) {
        // Each IP-only check starts a new step-up attempt.
        if (call.linkStepUp) {
            stepUpLink = null
        }
        call.trace.verificationLevel(RadarVerificationLevel.IP)

        prepareFraudPayload(call, null, config) { preparedPayload ->
            // Save the link for the user that sends the request. The app can change the user
            // while the request is in flight.
            val requestUserId = RadarSettings.getUserId(context)
            Radar.apiClient.trackIpOnly(
                stopped = RadarState.getStopped(context),
                foreground = RadarActivityLifecycleCallbacks.foreground,
                verifiedRequest = verifiedTrackRequest(call, preparedPayload, verifiedHost),
                callback = verifiedTrackCallback(call, cacheToken = false) { token ->
                    if (call.linkStepUp && token != null && token._id.isNotEmpty() &&
                        token.requiredVerificationLevel == RadarVerificationLevel.PRECISE
                    ) {
                        stepUpLink = StepUpLink(token._id, requestUserId, call.options.reason, call.options.transactionId)
                    }
                },
                parentSpan = call.trace
            )
        }
    }

    private fun runPreciseCheck(call: TrackVerifiedCall, config: RadarConfig, verifiedHost: String?) {
        call.trace.verificationLevel(RadarVerificationLevel.PRECISE)
        if (call.options.verificationLevel == RadarVerificationLevel.IP) {
            call.trace.desiredAccuracy(call.options.desiredAccuracy).beacons(call.options.beacons)
        }

        // The Play Integrity warm-up doesn't need the location, so it runs while the
        // location request does.
        RadarSDKFraud.warmUpIntegrity(context, config.googlePlayProjectNumber)

        Radar.locationManager.getLocation(
            call.options.desiredAccuracy,
            Radar.RadarLocationSource.FOREGROUND_LOCATION,
            object : Radar.RadarLocationCallback {
                override fun onComplete(status: RadarStatus, location: Location?, stopped: Boolean) {
                    if (status != RadarStatus.SUCCESS || location == null) {
                        complete(call, status)
                        return
                    }

                    prepareFraudPayload(call, location, config) { preparedPayload ->
                        collectBeacons(call, location) { beacons ->
                            sendPreciseTrack(call, location, beacons, preparedPayload, verifiedHost)
                        }
                    }
                }
            }.traced(call.trace, context)
        )
    }

    /**
     * Prepares the fraud payload, then calls [then] with it. When preparation fails, it calls the app's callback
     * at once, on the fraud SDK's callback thread, and does not call sendError.
     */
    private fun prepareFraudPayload(
        call: TrackVerifiedCall,
        location: Location?,
        config: RadarConfig,
        then: (RadarPreparedFraudPayload) -> Unit
    ) {
        RadarSDKFraud.prepareFraudPayload(context, logger, location, config.googlePlayProjectNumber, parentSpan = call.trace) { prepareStatus, preparedPayload ->
            val status = RadarSDKFraud.preparationStatus(prepareStatus, preparedPayload)
            if (status != RadarStatus.SUCCESS || preparedPayload == null) {
                call.callback.onComplete(status)
            } else {
                then(preparedPayload)
            }
        }
    }

    /**
     * Gets the beacons for a precise check, then calls [then]. It uses the continuously ranged beacons when there
     * are some. Otherwise it searches for nearby beacons and ranges them. [then] gets null when beacons were not
     * requested or ranging failed.
     */
    private fun collectBeacons(call: TrackVerifiedCall, location: Location, then: (Array<RadarBeacon>?) -> Unit) {
        val requestedBeacons = call.options.beacons
        if (requestedBeacons && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Radar.handler.post {
                val continuousBeacons = Radar.continuousBeaconManager.beacons(location)
                if (continuousBeacons != null) {
                    logger.d("Using continuously ranged beacons | beacons.size = ${continuousBeacons.size}")

                    call.trace.beaconSource("continuous")
                    then(continuousBeacons)
                } else {
                    call.trace.beaconSource("search")
                    searchAndRangeBeacons(call.trace, location, then)
                }
            }
        } else {
            // Beacons were requested, but ranging needs Android 8.0 (API 26) or later.
            if (requestedBeacons) {
                call.trace.beaconSource("skipped")
            }
            then(null)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun searchAndRangeBeacons(trace: RadarTraceSpan, location: Location, then: (Array<RadarBeacon>?) -> Unit) {
        RadarNearbyBeaconSearch.search(
            location,
            object : RadarApiClient.RadarSearchBeaconsApiCallback {
                override fun onComplete(
                    status: RadarStatus,
                    res: JSONObject?,
                    beacons: Array<RadarBeacon>?,
                    uuids: Array<String>?,
                    uids: Array<String>?
                ) {
                    // Continuous ranging couldn't serve this request, so it ranges this search's beacons from now on
                    // rather than searching again itself.
                    val continuousResult = RadarContinuousBeaconManager.SearchResult.fromResponse(status, beacons, uuids, uids)
                    Radar.handler.post {
                        Radar.continuousBeaconManager.onSearched(location, continuousResult)
                    }

                    // Ranges only. Background beacon monitoring isn't started here, so trackVerified() doesn't cause
                    // later unverified BEACON_ENTER tracks.
                    rangeSearchedBeacons(uuids, uids, beacons, background = false, startMonitoring = false, trace = trace, then = then)
                }
            },
            trace
        )
    }

    private fun sendPreciseTrack(
        call: TrackVerifiedCall,
        location: Location,
        beacons: Array<RadarBeacon>?,
        preparedPayload: RadarPreparedFraudPayload,
        verifiedHost: String?
    ) {
        val previousCheckId = if (call.linkStepUp) {
            matchingPreviousCheckId(call.options.reason, call.options.transactionId)
        } else {
            null
        }
        Radar.apiClient.track(
            location = location,
            stopped = RadarState.getStopped(context),
            foreground = RadarActivityLifecycleCallbacks.foreground,
            source = Radar.RadarLocationSource.FOREGROUND_LOCATION,
            replayed = false,
            beacons = beacons,
            verifiedRequest = verifiedTrackRequest(call, preparedPayload, verifiedHost, previousCheckId),
            // A successful precise check ends the step-up attempt, also when the link did not match (the app
            // started a new attempt).
            callback = verifiedTrackCallback(call, cacheToken = true) {
                if (call.linkStepUp) {
                    stepUpLink = null
                }
            },
            parentSpan = call.trace
        )
    }

    private fun verifiedTrackRequest(
        call: TrackVerifiedCall,
        preparedPayload: RadarPreparedFraudPayload,
        verifiedHost: String?,
        previousCheckId: String? = null
    ) = RadarVerifiedTrackRequest(
        preparedFraudPayload = preparedPayload,
        expectedCountryCode = expectedCountryCode,
        expectedStateCode = expectedStateCode,
        expectedAddress = expectedAddress,
        reason = call.options.reason ?: "manual",
        transactionId = call.options.transactionId,
        revealRiskId = revealRiskManager.getRevealRiskId(),
        verifiedHostOverride = verifiedHost,
        previousCheckId = previousCheckId
    )

    /**
     * Handles the precise and the IP-only track response. Only a precise token is cached, so
     * getVerifiedLocationToken and startTrackingVerified keep returning precise tokens.
     * [onSuccess] runs before the callback, only when the status is SUCCESS.
     */
    private fun verifiedTrackCallback(
        call: TrackVerifiedCall,
        cacheToken: Boolean,
        onSuccess: (RadarVerifiedLocationToken?) -> Unit
    ) = object : RadarApiClient.RadarTrackApiCallback {
        override fun onComplete(
            status: RadarStatus,
            res: JSONObject?,
            events: Array<RadarEvent>?,
            user: RadarUser?,
            nearbyGeofences: Array<RadarGeofence>?,
            config: RadarConfig?,
            token: RadarVerifiedLocationToken?
        ) {
            if (status == RadarStatus.SUCCESS) {
                revealRiskManager.clearRevealRiskId()
                Radar.locationManager.updateTrackingFromMeta(config?.meta)
                onSuccess(token)
            }
            if (cacheToken && token != null) {
                lastToken = token
                lastTokenElapsedRealtime = SystemClock.elapsedRealtime()
            }
            complete(call, status, token)
        }
    }

    // Calls the app's callback on the main thread. A failed status also goes to the receivers as an error.
    private fun complete(call: TrackVerifiedCall, status: RadarStatus, token: RadarVerifiedLocationToken? = null) {
        Radar.handler.post {
            if (status != RadarStatus.SUCCESS) {
                Radar.sendError(status)
            }
            call.callback.onComplete(status, token)
        }
    }

    private fun callTrackVerified(reason: String?) {
        if (!started) {
            return
        }

        trackVerified(
            RadarTrackVerifiedOptions(
                beacons = startedBeacons,
                desiredAccuracy = RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.HIGH,
                reason = reason
            ),
            callback = object : Radar.RadarTrackVerifiedCallback {
                override fun onComplete(status: RadarStatus, token: RadarVerifiedLocationToken?) {
                    scheduleNextIntervalWithLastToken()
                }
            }
        )
    }

    fun scheduleNextIntervalWithLastToken() {
        var minInterval: Int = startedInterval

        this.lastToken?.takeIf { it.format != RadarResponseFormat.ID }?.let {
            val lastTokenElapsed = (SystemClock.elapsedRealtime() - this.lastTokenElapsedRealtime).toInt() / 1000

            // if expiresIn is shorter than interval, override interval
            // re-request early to maximize the likelihood that a cached token is available
            minInterval = minOf(it.expiresIn - lastTokenElapsed, startedInterval)

            logger.d("Calculated next interval | minInterval = $minInterval; expiresIn = ${it.expiresIn}; lastTokenElapsed = $lastTokenElapsed; startedInterval = $startedInterval")
        }

        // Request the next token 10 seconds early, and no sooner than 10 seconds from now.
        val interval = (minInterval - 10).coerceAtLeast(10)

        if (runnable == null) {
            runnable = Runnable {
                logger.d("Token request interval fired")

                callTrackVerified("interval")
            }
        }

        runnable?.let {
            handler.removeCallbacks(it)

            if (!started) {
                return
            }

            logger.d("Requesting token again in $interval seconds")

            handler.postDelayed(it, interval * 1000L)
        }
    }

    fun startTrackingVerified(interval: Int, beacons: Boolean) {
        stopTrackingVerified()

        started = true
        startedInterval = interval
        startedBeacons = beacons

        updateMonitoringState()

        if (startedInterval < 20) {
            Radar.locationManager.locationClient.requestLocationUpdates(RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.HIGH, 0, 0, RadarLocationReceiver.getVerifiedLocationPendingIntent(context))
        }

        if (this.isLastTokenValid()) {
            this.scheduleNextIntervalWithLastToken()
        } else {
            callTrackVerified("start")
        }
    }

    fun stopTrackingVerified() {
        this.started = false

        try {
            if (startedInterval < 20) {
                Radar.locationManager.locationClient.removeLocationUpdates(RadarLocationReceiver.getVerifiedLocationPendingIntent(context))
            }

            updateMonitoringState()

            runnable?.let {
                handler.removeCallbacks(it)
            }
        } catch (e: Exception) {
            Radar.logger.e("Error unregistering callbacks", Radar.RadarLogType.SDK_EXCEPTION, e)
        }
    }

    fun updateMonitoringState() {
        val shouldMonitor = this.started || Radar.hasVerifiedReceiver()
        if (shouldMonitor) {
            startMonitoringIpChanges()
        } else {
            stopMonitoringIpChanges()
        }
    }

    private fun startMonitoringIpChanges() {
        if (networkCallback != null) {
            return
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_BLUETOOTH)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val handleNetworkChange = {
            val ips = getIPs()
            var changed = false
            val ipsValid = ips != "error"

            if (lastIPs == null) {
                logger.d("First time getting IPs")
                changed = false
            } else if (!ipsValid) {
                logger.d("Error getting IPs")
                changed = true
            } else if (ips != lastIPs) {
                logger.d("IPs changed | ips = $ips; lastIPs = $lastIPs")
                changed = true
            } else {
                logger.d("IPs unchanged")
            }
            lastIPs = ips

            if (changed && ipsValid) {
                val debounceMs = RadarSettings.getIpChangeDebounceIntervalMs(context)
                val now = SystemClock.elapsedRealtime()
                if (now - lastIpChangedDeliveredAtMs >= debounceMs) {
                    lastIpChangedDeliveredAtMs = now
                    Radar.sendIpChanged()
                }
            }

            if (changed && started) {
                callTrackVerified("ip_change")
            }
        }

        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                logger.d("Network connected")
                handleNetworkChange()
            }

            override fun onLost(network: Network) {
                super.onLost(network)
                logger.d("Network lost")
                handleNetworkChange()
            }
        }

        networkCallback?.let {
            connectivityManager.registerNetworkCallback(request, it)
        }
    }

    private fun stopMonitoringIpChanges() {
        try {
            networkCallback?.let {
                connectivityManager.unregisterNetworkCallback(it)
            }
        } catch (e: Exception) {
            Radar.logger.e("Error unregistering network callback", Radar.RadarLogType.SDK_EXCEPTION, e)
        }
        networkCallback = null
    }

    fun getVerifiedLocationToken(beacons: Boolean, desiredAccuracy: RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy, callback: Radar.RadarTrackVerifiedCallback? = null) {
        if (this.isLastTokenValid()) {
            Radar.flushLogs()

            callback?.onComplete(Radar.RadarStatus.SUCCESS, this.lastToken)

            return
        }

        trackVerified(RadarTrackVerifiedOptions(beacons, desiredAccuracy, reason = "last_token_invalid"), callback = callback)
    }

    fun clearVerifiedLocationToken() {
        this.lastToken = null
    }

    fun isLastTokenValid(): Boolean {
        val lastToken = this.lastToken ?: return false

        val lastTokenElapsed =
            (SystemClock.elapsedRealtime() - this.lastTokenElapsedRealtime) / 1000

        val lastTokenValid =
            lastTokenElapsed < lastToken.expiresIn && lastToken.passed

        if (lastTokenValid) {
            Radar.logger.d("Last token valid | lastToken.expiresIn = ${lastToken.expiresIn}; lastTokenElapsed = $lastTokenElapsed; lastToken.passed = ${lastToken.passed}")
        } else {
            Radar.logger.d("Last token invalid | lastToken.expiresIn = ${lastToken.expiresIn}; lastTokenElapsed = $lastTokenElapsed; lastToken.passed = ${lastToken.passed}")
        }

        return lastTokenValid
    }

    fun setExpectedJurisdiction(countryCode: String?, stateCode: String?) {
        this.expectedCountryCode = countryCode
        this.expectedStateCode = stateCode
    }

    fun setExpectedAddress(address: String?) {
        this.expectedAddress = address
    }

    fun getIPs(): String {
        val ips = mutableListOf<String>()

        try {
            val interfaces: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface: NetworkInterface = interfaces.nextElement()
                val addresses: Enumeration<InetAddress> = networkInterface.inetAddresses

                while (addresses.hasMoreElements()) {
                    val address: InetAddress = addresses.nextElement()
                    address.hostAddress?.let { ips.add(it) }
                }
            }
        } catch (e: Exception) {
            logger.d("Error getting IPs | e = ${e.localizedMessage}")

            return "error"
        }

        if (ips.size > 0) {
            return ips.joinToString(",")
        }

        return "error"
    }
}
