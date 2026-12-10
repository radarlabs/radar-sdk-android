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
    private var lastTokenBeacons: Boolean = false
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

    fun trackVerified(
        beacons: Boolean = false,
        desiredAccuracy: RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy = RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.MEDIUM,
        reason: String? = null,
        transactionId: String? = null,
        verificationLevel: RadarVerificationLevel = RadarVerificationLevel.PRECISE,
        // True only for the public trackVerified calls. startTrackingVerified and
        // getVerifiedLocationToken do not take part in step-up, so they do not read or change the link.
        linkStepUp: Boolean = false,
        callback: Radar.RadarTrackVerifiedCallback? = null
    ) {
        val verificationManager = this
        val lastTokenBeacons = beacons

        val usage = "trackVerified"

        val trace = RadarTraceSpan.start("radar.track_verified") {
            verifiedRequestedLevel(verificationLevel)
            // An IP-level call can run an IP-only check, where these have no effect. Its span gets them only
            // when a precise check runs.
            if (verificationLevel == RadarVerificationLevel.PRECISE) {
                desiredAccuracy(desiredAccuracy)
                beacons(beacons)
            }
            verifiedFailover(false)
            trackContext(context)
        }
        val tracedCallback = trace.endingWith(callback)

        // Handles the precise and the IP-only track response. Only a precise token is cached, so
        // getVerifiedLocationToken and startTrackingVerified keep returning precise tokens.
        // [onSuccess] runs before the callback, only when the status is SUCCESS.
        fun trackApiCallback(
            cacheToken: Boolean,
            onSuccess: (RadarVerifiedLocationToken?) -> Unit
        ) = object : RadarApiClient.RadarTrackApiCallback {
            override fun onComplete(
                status: Radar.RadarStatus,
                res: JSONObject?,
                events: Array<RadarEvent>?,
                user: RadarUser?,
                nearbyGeofences: Array<RadarGeofence>?,
                config: RadarConfig?,
                token: RadarVerifiedLocationToken?
            ) {
                if (status == Radar.RadarStatus.SUCCESS) {
                    revealRiskManager.clearRevealRiskId()

                    Radar.locationManager.updateTrackingFromMeta(
                        config?.meta
                    )

                    onSuccess(token)
                }
                if (cacheToken && token != null) {
                    verificationManager.lastToken = token
                    verificationManager.lastTokenElapsedRealtime = SystemClock.elapsedRealtime()
                    verificationManager.lastTokenBeacons = lastTokenBeacons
                }
                Radar.handler.post {
                    if (status != Radar.RadarStatus.SUCCESS) {
                        Radar.sendError(status)
                    }

                    tracedCallback.onComplete(status, token)
                }
            }
        }

        val continueWithConfig = { status: Radar.RadarStatus, config: RadarConfig?, chosenVerifiedHost: String? ->
            if (status != Radar.RadarStatus.SUCCESS || config == null) {
                Radar.handler.post {
                    if (status != Radar.RadarStatus.SUCCESS) {
                        Radar.sendError(status)
                    }

                    tracedCallback.onComplete(status)
                }
            } else if (verificationLevel == RadarVerificationLevel.IP && !canGetLocationWithoutPrompt()) {
                // An IP-only check: no location request, no permission prompt, and no beacons.
                // Each IP-only check starts a new step-up attempt.
                if (linkStepUp) {
                    stepUpLink = null
                }
                trace.verifiedLevel(RadarVerificationLevel.IP)
                RadarSDKFraud.prepareFraudPayload(context, logger, null, config.googlePlayProjectNumber, parentSpan = trace) { status, preparedPayload ->
                    if (status != RadarStatus.SUCCESS || preparedPayload == null) {
                        tracedCallback.onComplete(
                            if (status == RadarStatus.SUCCESS) RadarStatus.ERROR_BAD_REQUEST else status
                        )
                        return@prepareFraudPayload
                    }

                    // Save the link for the user that sends the request. The app can change the user
                    // while the request is in flight.
                    val requestUserId = RadarSettings.getUserId(context)
                    Radar.apiClient.trackIp(
                        stopped = RadarState.getStopped(verificationManager.context),
                        foreground = RadarActivityLifecycleCallbacks.foreground,
                        encrypted = false,
                        expectedCountryCode = verificationManager.expectedCountryCode,
                        expectedStateCode = verificationManager.expectedStateCode,
                        expectedAddress = verificationManager.expectedAddress,
                        reason = reason ?: "manual",
                        transactionId = transactionId,
                        revealRiskId = revealRiskManager.getRevealRiskId(),
                        preparedFraudPayload = preparedPayload,
                        callback = trackApiCallback(cacheToken = false) { token ->
                            if (linkStepUp && token != null && token._id.isNotEmpty() &&
                                token.requiredVerificationLevel == RadarVerificationLevel.PRECISE
                            ) {
                                stepUpLink = StepUpLink(token._id, requestUserId, reason, transactionId)
                            }
                        },
                        verifiedHostOverride = chosenVerifiedHost,
                        parentSpan = trace
                    )
                }
            } else {
                trace.verifiedLevel(RadarVerificationLevel.PRECISE)
                if (verificationLevel == RadarVerificationLevel.IP) {
                    trace.desiredAccuracy(desiredAccuracy).beacons(beacons)
                }
                val googlePlayProjectNumber = config.googlePlayProjectNumber

                // The Play Integrity warm-up doesn't need the location, so it runs while the
                // location request does.
                RadarSDKFraud.warmUpIntegrity(context, googlePlayProjectNumber)

                Radar.locationManager.getLocation(
                    desiredAccuracy,
                    Radar.RadarLocationSource.FOREGROUND_LOCATION,
                    object :
                        Radar.RadarLocationCallback {
                        override fun onComplete(
                            status: Radar.RadarStatus,
                            location: Location?,
                            stopped: Boolean
                        ) {
                            if (status != Radar.RadarStatus.SUCCESS || location == null) {
                                Radar.handler.post {
                                    if (status != Radar.RadarStatus.SUCCESS) {
                                        Radar.sendError(status)
                                    }

                                    tracedCallback.onComplete(status)
                                }

                                return
                            }

                            RadarSDKFraud.prepareFraudPayload(context, logger, location, googlePlayProjectNumber, parentSpan = trace) { status, preparedPayload ->
                                if (status != RadarStatus.SUCCESS || preparedPayload == null) {
                                    tracedCallback.onComplete(
                                        if (status == RadarStatus.SUCCESS) RadarStatus.ERROR_BAD_REQUEST else status
                                    )
                                    return@prepareFraudPayload
                                }

                                val callTrackApi = { beacons: Array<RadarBeacon>? ->
                                    Radar.apiClient.track(
                                        location,
                                        RadarState.getStopped(verificationManager.context),
                                        RadarActivityLifecycleCallbacks.foreground,
                                        Radar.RadarLocationSource.FOREGROUND_LOCATION,
                                        false,
                                        beacons,
                                        true,
                                        false,
                                        verificationManager.expectedCountryCode,
                                        verificationManager.expectedStateCode,
                                        verificationManager.expectedAddress,
                                        reason ?: "manual",
                                        transactionId,
                                        revealRiskManager.getRevealRiskId(),
                                        preparedPayload,
                                        // A successful precise check ends the step-up attempt, also when the
                                        // link did not match (the app started a new attempt).
                                        callback = trackApiCallback(cacheToken = true) {
                                            if (linkStepUp) {
                                                stepUpLink = null
                                            }
                                        },
                                        verifiedHostOverride = chosenVerifiedHost,
                                        parentSpan = trace,
                                        previousCheckId = if (linkStepUp) matchingPreviousCheckId(reason, transactionId) else null
                                    )
                                }

                                @RequiresApi(Build.VERSION_CODES.O)
                                fun rangeBeaconsAndTrack() {
                                    RadarNearbyBeaconSearch.search(
                                        location,
                                        object : RadarApiClient.RadarSearchBeaconsApiCallback {
                                            override fun onComplete(
                                                status: Radar.RadarStatus,
                                                res: JSONObject?,
                                                beacons: Array<RadarBeacon>?,
                                                uuids: Array<String>?,
                                                uids: Array<String>?
                                            ) {
                                                // Continuous ranging couldn't serve this request, so
                                                // it ranges this search's beacons from now on rather
                                                // than searching again itself.
                                                val continuousResult = RadarContinuousBeaconManager.SearchResult.fromResponse(status, beacons, uuids, uids)
                                                Radar.handler.post {
                                                    Radar.continuousBeaconManager.onSearched(location, continuousResult)
                                                }

                                                // Ranges only. Background beacon monitoring isn't started here, so
                                                // trackVerified() doesn't cause later unverified BEACON_ENTER tracks.
                                                if (!uuids.isNullOrEmpty() || !uids.isNullOrEmpty()) {
                                                    Radar.oneShotBeaconManager.rangeBeaconUUIDs(
                                                        uuids,
                                                        uids,
                                                        false,
                                                        object : Radar.RadarBeaconCallback {
                                                            override fun onComplete(
                                                                status: Radar.RadarStatus,
                                                                beacons: Array<RadarBeacon>?
                                                            ) {
                                                                if (status != Radar.RadarStatus.SUCCESS || beacons == null) {
                                                                    callTrackApi(null)

                                                                    return
                                                                }

                                                                callTrackApi(beacons)
                                                            }
                                                        }.traced(trace, "uuids")
                                                    )
                                                } else if (beacons != null) {
                                                    Radar.oneShotBeaconManager.rangeBeacons(
                                                        beacons,
                                                        false,
                                                        object : Radar.RadarBeaconCallback {
                                                            override fun onComplete(
                                                                status: Radar.RadarStatus,
                                                                beacons: Array<RadarBeacon>?
                                                            ) {
                                                                if (status != Radar.RadarStatus.SUCCESS || beacons == null) {
                                                                    callTrackApi(null)

                                                                    return
                                                                }

                                                                callTrackApi(beacons)
                                                            }
                                                        }.traced(trace, "beacons")
                                                    )
                                                } else {
                                                    callTrackApi(arrayOf())
                                                }
                                            }
                                        },
                                        trace
                                    )
                                }

                                if (beacons && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    Radar.handler.post {
                                        val continuousBeacons = Radar.continuousBeaconManager.beacons(location)
                                        if (continuousBeacons != null) {
                                            logger.d("Using continuously ranged beacons | beacons.size = ${continuousBeacons.size}")

                                            trace.beaconSource("continuous")
                                            callTrackApi(continuousBeacons)
                                        } else {
                                            trace.beaconSource("search")
                                            rangeBeaconsAndTrack()
                                        }
                                    }
                                } else {
                                    // Beacons were requested, but ranging needs Android 8.0 (API 26) or later.
                                    if (beacons) {
                                        trace.beaconSource("skipped")
                                    }
                                    callTrackApi(null)
                                }
                            }
                        }
                    }.traced(trace, context)
                )
            }
        }

        Radar.apiClient.getConfig(
            usage = usage,
            verified = true,
            callback = object : RadarApiClient.RadarGetConfigApiCallback {
                override fun onComplete(status: Radar.RadarStatus, config: RadarConfig?) {
                    config?.let {
                        continueWithConfig(status, config, null)
                        return
                    }

                    val secondary = RadarSettings.getDefaultVerifiedHostSecondary()
                    logger.d("trackVerified: primary verified host returned non-Radar response, retrying on secondary=$secondary")

                    trace.verifiedFailover(true)
                    Radar.apiClient.getConfig(
                        usage = usage,
                        verified = true,
                        verifiedHostOverride = secondary,
                        callback = object : RadarApiClient.RadarGetConfigApiCallback {
                            override fun onComplete(status: Radar.RadarStatus, config: RadarConfig?) {
                                continueWithConfig(status, config, secondary)
                            }
                        },
                        parentSpan = trace
                    )
                }
            },
            parentSpan = trace
        )
    }

    private fun callTrackVerified(reason: String?) {
        val verificationManager = this

        if (!verificationManager.started) {
            return
        }

        verificationManager.trackVerified(
            this.startedBeacons,
            RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.HIGH,
            reason,
            null,
            callback = object : Radar.RadarTrackVerifiedCallback {
                override fun onComplete(
                    status: Radar.RadarStatus,
                    token: RadarVerifiedLocationToken?
                ) {
                    verificationManager.scheduleNextIntervalWithLastToken()
                }
            }
        )
    }

    fun scheduleNextIntervalWithLastToken() {
        val verificationManager = this

        var minInterval: Int = verificationManager.startedInterval

        this.lastToken?.takeIf { it.format != RadarResponseFormat.ID }?.let {
            val lastTokenElapsed = (SystemClock.elapsedRealtime() - this.lastTokenElapsedRealtime).toInt() / 1000

            // if expiresIn is shorter than interval, override interval
            // re-request early to maximize the likelihood that a cached token is available
            minInterval = minOf(it.expiresIn - lastTokenElapsed, verificationManager.startedInterval)

            verificationManager.logger.d("Calculated next interval | minInterval = $minInterval; expiresIn = ${it.expiresIn}; lastTokenElapsed = $lastTokenElapsed; startedInterval = ${verificationManager.startedInterval}")
        }

        var interval = minInterval - 10

        // min interval is 10 seconds
        if (interval < 10) {
            interval = 10
        }

        if (runnable == null) {
            runnable = Runnable {
                verificationManager.logger.d("Token request interval fired")

                callTrackVerified("interval")
            }
        }

        runnable?.let {
            handler.removeCallbacks(it)

            if (!verificationManager.started) {
                return
            }

            verificationManager.logger.d("Requesting token again in $interval seconds")

            handler.postDelayed(it, interval * 1000L)
        }
    }

    fun startTrackingVerified(interval: Int, beacons: Boolean) {
        val verificationManager = this

        verificationManager.stopTrackingVerified()

        verificationManager.started = true
        verificationManager.startedInterval = interval
        verificationManager.startedBeacons = beacons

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
        val verificationManager = this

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
            val ips = verificationManager.getIPs()
            var changed = false
            val ipsValid = ips != "error"

            if (verificationManager.lastIPs == null) {
                verificationManager.logger.d("First time getting IPs")
                changed = false
            } else if (!ipsValid) {
                verificationManager.logger.d("Error getting IPs")
                changed = true
            } else if (ips != verificationManager.lastIPs) {
                verificationManager.logger.d("IPs changed | ips = $ips; lastIPs = ${verificationManager.lastIPs}")
                changed = true
            } else {
                verificationManager.logger.d("IPs unchanged")
            }
            verificationManager.lastIPs = ips

            if (changed && ipsValid) {
                val debounceMs = RadarSettings.getIpChangeDebounceIntervalMs(verificationManager.context)
                val now = SystemClock.elapsedRealtime()
                if (now - verificationManager.lastIpChangedDeliveredAtMs >= debounceMs) {
                    verificationManager.lastIpChangedDeliveredAtMs = now
                    Radar.sendIpChanged()
                }
            }

            if (changed && verificationManager.started) {
                callTrackVerified("ip_change")
            }
        }

        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                verificationManager.logger.d("Network connected")
                handleNetworkChange()
            }

            override fun onLost(network: Network) {
                super.onLost(network)
                verificationManager.logger.d("Network lost")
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

        this.trackVerified(beacons, desiredAccuracy, "last_token_invalid", null, callback = callback)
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
