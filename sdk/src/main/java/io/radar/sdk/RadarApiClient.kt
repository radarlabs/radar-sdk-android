package io.radar.sdk

import android.content.Context
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import io.radar.sdk.Radar.RadarAddressVerificationStatus
import io.radar.sdk.Radar.RadarLocationSource
import io.radar.sdk.Radar.RadarStatus
import io.radar.sdk.Radar.locationManager
import io.radar.sdk.model.RadarAddress
import io.radar.sdk.model.RadarAutocompleteEnrichedAddress
import io.radar.sdk.model.RadarBeacon
import io.radar.sdk.model.RadarConfig
import io.radar.sdk.model.RadarContext
import io.radar.sdk.model.RadarCoordinate
import io.radar.sdk.model.RadarEvent
import io.radar.sdk.model.RadarEvent.RadarEventVerification
import io.radar.sdk.model.RadarGeofence
import io.radar.sdk.model.RadarInAppMessage
import io.radar.sdk.model.RadarLog
import io.radar.sdk.model.RadarMeta
import io.radar.sdk.model.RadarPlace
import io.radar.sdk.model.RadarReplay
import io.radar.sdk.model.RadarResponseFormat
import io.radar.sdk.model.RadarRevealRiskToken
import io.radar.sdk.model.RadarRouteMatrix
import io.radar.sdk.model.RadarRoutes
import io.radar.sdk.model.RadarTrip
import io.radar.sdk.model.RadarTripLeg
import io.radar.sdk.model.RadarUser
import io.radar.sdk.model.RadarVerificationLevel
import io.radar.sdk.model.RadarVerifiedLocationToken
import java.net.URLEncoder
import java.util.EnumSet
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// The request field for the step-up link. The server has not confirmed the name yet.
private const val PREVIOUS_CHECK_ID = "previousCheckId"

internal class RadarApiClient(
    private val context: Context,
    private var logger: RadarLogger,
    internal var apiHelper: RadarApiHelper = RadarApiHelper(logger)
) {

    interface RadarTrackApiCallback {
        fun onComplete(
            status: RadarStatus,
            res: JSONObject? = null,
            events: Array<RadarEvent>? = null,
            user: RadarUser? = null,
            nearbyGeofences: Array<RadarGeofence>? = null,
            config: RadarConfig? = null,
            token: RadarVerifiedLocationToken? = null
        )
    }

    interface RadarGetConfigApiCallback {
        fun onComplete(status: RadarStatus, config: RadarConfig? = null)
    }

    interface RadarTripApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, trip: RadarTrip? = null, events: Array<RadarEvent>? = null)
    }

    interface RadarTripLegApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, trip: RadarTrip? = null, leg: RadarTripLeg? = null, events: Array<RadarEvent>? = null)
    }

    interface RadarContextApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, context: RadarContext? = null)
    }

    interface RadarSearchPlacesApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, places: Array<RadarPlace>? = null)
    }

    interface RadarSearchGeofencesApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, geofences: Array<RadarGeofence>? = null)
    }

    interface RadarSearchBeaconsApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, beacons: Array<RadarBeacon>? = null, uuids: Array<String>? = null, uids: Array<String>? = null)
    }

    interface RadarValidateAddressAPICallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, address: RadarAddress? = null, verificationStatus: RadarAddressVerificationStatus? = null)
    }

    interface RadarGeocodeApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, addresses: Array<RadarAddress>? = null)
    }

    interface RadarAutocompleteSelectApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, address: RadarAutocompleteEnrichedAddress? = null)
    }

    interface RadarIpGeocodeApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, address: RadarAddress? = null, proxy: Boolean = false, throwable: Throwable? = null)
    }

    interface RadarDistanceApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, routes: RadarRoutes? = null)
    }

    interface RadarMatrixApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null, matrix: RadarRouteMatrix? = null)
    }

    interface RadarSendEventApiCallback {
        fun onComplete(
            status: RadarStatus,
            res: JSONObject? = null,
            event: RadarEvent? = null
        )
    }

    internal interface RadarSyncRegionApiCallback {
        fun onComplete(
            status: RadarStatus,
            geofences: Array<RadarGeofence>? = null,
            places: Array<RadarPlace>? = null,
            beacons: Array<RadarBeacon>? = null,
            regionCenter: RadarCoordinate? = null,
            regionRadius: Double? = null
        )
    }

    internal interface RadarLogCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null)
    }

    internal interface RadarTraceCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null)
    }

    internal interface RadarReplayApiCallback {
        fun onComplete(status: RadarStatus, res: JSONObject? = null)
    }

    private fun headers(publishableKey: String): Map<String, String> {
        val networkType = RadarUtils.getConnectionType(context)
        val applicationInfo = RadarUtils.getApplicationInfo(context)

        val headers = mutableMapOf(
            "Authorization" to publishableKey,
            "Content-Type" to "application/json",
            "X-Radar-Config" to "true",
            "X-Radar-Device-Make" to RadarUtils.deviceMake,
            "X-Radar-Device-Model" to RadarUtils.deviceModel,
            "X-Radar-Device-OS" to RadarUtils.deviceOS,
            "X-Radar-Device-Type" to RadarUtils.DEVICE_TYPE,
            "X-Radar-SDK-Version" to RadarUtils.SDK_VERSION,
            "X-Radar-Mobile-Origin" to context.packageName,
            "X-Radar-Network-Type" to networkType.value,
            "X-Radar-App-Info" to JSONObject(applicationInfo).toString()
        )
        if (RadarSettings.isXPlatform(context)) {
            headers["X-Radar-X-Platform-SDK-Type"] = RadarSettings.getXPlatformSDKType(context)
            headers["X-Radar-X-Platform-SDK-Version"] = RadarSettings.getXPlatformSDKVersion(context)
        } else {
            headers["X-Radar-X-Platform-SDK-Type"] = RadarUtils.NATIVE_X_PLATFORM_SDK_TYPE
        }
        val product = RadarSettings.getProduct(context)
        if (product != null) {
            headers["X-Radar-Product"] = product
        }
        return headers
    }

    internal fun getConfig(
        usage: String,
        verified: Boolean = false,
        verifiedHostOverride: String? = null,
        callback: RadarGetConfigApiCallback? = null,
        parentSpan: RadarTraceSpan? = null
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)
            return
        }

        val sessionId = RadarSettings.getSessionId(context)
        val queryParams = StringBuilder()
        queryParams.append("installId=${RadarSettings.getInstallId(context)}")
        queryParams.append("&sessionId=$sessionId")
        val id = RadarSettings.getId(context)
        if (id != null) {
            queryParams.append("&id=$id")
        }
        queryParams.append("&locationAuthorization=${RadarUtils.getLocationAuthorization(context)}")
        queryParams.append("&locationAccuracyAuthorization=${RadarUtils.getLocationAccuracyAuthorization(context)}")
        queryParams.append("&notificationAuthorization=${RadarUtils.getNotificationAuthorization(context)}")
        queryParams.append("&verified=$verified")
        queryParams.append("&usage=$usage")
        val clientSdkConfiguration = RadarSettings.getClientSdkConfiguration(context).toString()
        queryParams.append("&clientSdkConfiguration=${URLEncoder.encode(clientSdkConfiguration, "utf-8")}")

        val path = "v1/config?$queryParams"
        val headers = headers(publishableKey)
        val span = parentSpan?.child("GET /v1/config", RadarSpanKind.CLIENT)

        apiHelper.request(
            context, "GET", path, headers, null, false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status == RadarStatus.SUCCESS) {
                        Radar.flushLogs()
                        applyTraceSamplingDecision(sessionId, res?.optJSONObject("meta")?.optJSONObject("sdkConfiguration"), after = parentSpan)
                    }
                    val config = if (res?.has("meta") == true) RadarConfig.fromJson(res) else null
                    callback?.onComplete(status, config)
                }
            },
            extendedTimeout = false, stream = true, verified = verified, verifiedHostOverride = verifiedHostOverride,
            traceSpan = span
        )
    }

    /**
     * Applies `tracingEnabled` from a successful config or track response to the session the request was made for.
     * With [after], a sampled decision's flush waits until that span ends, so the upload includes the request's trace.
     */
    private fun applyTraceSamplingDecision(sessionId: String, settings: JSONObject?, after: RadarTraceSpan? = null) {
        Radar.traceManager?.onSamplingDecision(sessionId, settings?.optBoolean("tracingEnabled", false) == true, flushAfter = after)
    }

    internal fun log(logs: List<RadarLog>, callback: RadarLogCallback?) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)
            return
        }
        val params = JSONObject()
        try {
            params.putOpt("id", RadarSettings.getId(context))
            params.putOpt("deviceId", RadarUtils.getDeviceId(context))
            params.putOpt("installId", RadarSettings.getInstallId(context))
            params.putOpt("sessionId", RadarSettings.getSessionId(context))
            val array = JSONArray()
            logs.forEach { log -> array.put(log.toJson()) }
            params.putOpt("logs", array)
        } catch (e: JSONException) {
            callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)
            return
        }
        val path = "v1/logs"
        apiHelper.request(
            context = context,
            method = "POST",
            path = path,
            headers = headers(publishableKey),
            params = params,
            sleep = false,
            callback = object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    callback?.onComplete(status, res)
                }
            },
            extendedTimeout = false,
            stream = true,
            logPayload = false // avoid logging the logging call
        )
    }

    internal fun postTraces(payload: JSONObject, publishableKey: String, callback: RadarTraceCallback?) {
        apiHelper.request(
            context = context,
            method = "POST",
            path = "v1/traces",
            headers = headers(publishableKey),
            params = payload,
            sleep = false,
            callback = object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    callback?.onComplete(status, res)
                }
            },
            logPayload = false,
            queue = RadarRequestQueue.BACKGROUND
        )
    }

    internal fun replay(replays: List<RadarReplay>, callback: RadarReplayApiCallback?, parentSpan: RadarTraceSpan? = null) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val params = JSONObject()
        val replaysList = mutableListOf<JSONObject>()
        for (replay in replays) {
            replaysList.add(replay.replayParams)
        }
        params.putOpt("replays", JSONArray(replaysList))

        val path = "v1/track/replay"
        parentSpan?.replayed()
        val span = parentSpan?.child("POST /v1/track/replay", RadarSpanKind.CLIENT)?.replayCount(replays.size)
        apiHelper.request(
            context = context,
            method = "POST",
            path = path,
            headers = headers(publishableKey),
            params = params,
            sleep = false,
            callback = object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS) {
                        Radar.sendError(status)
                    }

                    val events = res?.optJSONArray("events")?.let { eventsArr ->
                        RadarEvent.fromJson(eventsArr)
                    }
                    val user = res?.optJSONObject("user")?.let { userObj ->
                        RadarUser.fromJson(userObj)
                    }

                    if (!events.isNullOrEmpty()) {
                        Radar.sendEvents(events, user)
                    }

                    callback?.onComplete(status, res)
                }
            },
            extendedTimeout = true,
            stream = false,
            logPayload = false,
            traceSpan = span
        )
    }

    /** Sends a track request with a device location. */
    internal fun track(
        location: Location,
        stopped: Boolean,
        foreground: Boolean,
        source: RadarLocationSource,
        replayed: Boolean,
        beacons: Array<RadarBeacon>?,
        verified: Boolean = false,
        encrypted: Boolean? = false,
        expectedCountryCode: String? = null,
        expectedStateCode: String? = null,
        expectedAddress: String? = null,
        reason: String? = null,
        transactionId: String? = null,
        revealRiskId: String? = null,
        preparedFraudPayload: RadarPreparedFraudPayload? = null,
        callback: RadarTrackApiCallback? = null,
        verifiedHostOverride: String? = null,
        parentSpan: RadarTraceSpan? = null,
        previousCheckId: String? = null
    ) {
        trackInternal(
            location,
            stopped,
            foreground,
            source,
            replayed,
            beacons,
            verified,
            encrypted,
            expectedCountryCode,
            expectedStateCode,
            expectedAddress,
            reason,
            transactionId,
            revealRiskId,
            preparedFraudPayload,
            callback,
            verifiedHostOverride,
            parentSpan,
            previousCheckId
        )
    }

    /**
     * Sends an IP-only verified track request. The request has no device location, and the
     * response does not change location, geofence, or trip state. The source is always
     * FOREGROUND_LOCATION, so the request is sent now and never batched.
     */
    internal fun trackIp(
        stopped: Boolean,
        foreground: Boolean,
        encrypted: Boolean? = false,
        expectedCountryCode: String? = null,
        expectedStateCode: String? = null,
        expectedAddress: String? = null,
        reason: String? = null,
        transactionId: String? = null,
        revealRiskId: String? = null,
        preparedFraudPayload: RadarPreparedFraudPayload? = null,
        callback: RadarTrackApiCallback? = null,
        verifiedHostOverride: String? = null,
        parentSpan: RadarTraceSpan? = null
    ) {
        trackInternal(
            location = null,
            stopped = stopped,
            foreground = foreground,
            // A foreground source also keeps the request out of the track batch.
            source = RadarLocationSource.FOREGROUND_LOCATION,
            replayed = false,
            beacons = null,
            verified = true,
            encrypted = encrypted,
            expectedCountryCode = expectedCountryCode,
            expectedStateCode = expectedStateCode,
            expectedAddress = expectedAddress,
            reason = reason,
            transactionId = transactionId,
            revealRiskId = revealRiskId,
            preparedFraudPayload = preparedFraudPayload,
            callback = callback,
            verifiedHostOverride = verifiedHostOverride,
            parentSpan = parentSpan,
            // An IP-only check never links to an earlier check.
            previousCheckId = null
        )
    }

    /** A null [location] is only valid for a verified request (see [trackIp]). */
    private fun trackInternal(
        location: Location?,
        stopped: Boolean,
        foreground: Boolean,
        source: RadarLocationSource,
        replayed: Boolean,
        beacons: Array<RadarBeacon>?,
        verified: Boolean,
        encrypted: Boolean?,
        expectedCountryCode: String?,
        expectedStateCode: String?,
        expectedAddress: String?,
        reason: String?,
        transactionId: String?,
        revealRiskId: String?,
        preparedFraudPayload: RadarPreparedFraudPayload?,
        callback: RadarTrackApiCallback?,
        verifiedHostOverride: String?,
        parentSpan: RadarTraceSpan?,
        previousCheckId: String?
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val requestedLevel = if (location == null) RadarVerificationLevel.IP else RadarVerificationLevel.PRECISE

        val params = JSONObject()
        val options = Radar.getTrackingOptions()
        val tripOptions = RadarSettings.getTripOptions(context)
        val anonymous = RadarSettings.getAnonymousTrackingEnabled(context)
        // Anonymous tracks don't send a session, so the response has no sampling decision for one.
        var sessionId: String? = null
        val locationMetadata = JSONObject()
        try {
            params.putOpt("anonymous", anonymous)
            if (anonymous) {
                params.putOpt("deviceId", "anonymous")
                params.putOpt("geofenceIds", JSONArray(RadarState.getGeofenceIds(context)))
                params.putOpt("placeId", RadarState.getPlaceId(context))
                params.putOpt("regionIds", JSONArray(RadarState.getRegionIds(context)))
                params.putOpt("beaconIds", JSONArray(RadarState.getBeaconIds(context)))
            } else {
                sessionId = RadarSettings.getSessionId(context)
                putUserParameters(params, sessionId)
            }

            // The server runs an IP-only check only when the request has no location and asks for it
            // with verificationLevel "ip". A request with a location is always a precise check.
            if (location != null) {
                putLocationParameters(params, locationMetadata, location, foreground)
            } else {
                params.putOpt("verificationLevel", RadarVerificationLevel.IP.value)
            }

            params.putOpt("foreground", foreground)
            params.putOpt("stopped", stopped)
            params.putOpt("replayed", replayed)
            params.putOpt("source", Radar.stringForSource(source))
            putDeviceParameters(params)

            // An IP-only check has no location, so the server does not use trips for it.
            if (location != null && tripOptions != null) {
                val tripOptionsObj = JSONObject()
                tripOptionsObj.putOpt("version", "2")
                tripOptionsObj.putOpt("externalId", tripOptions.externalId)
                tripOptionsObj.putOpt("metadata", tripOptions.metadata)
                tripOptionsObj.putOpt("destinationGeofenceTag", tripOptions.destinationGeofenceTag)
                tripOptionsObj.putOpt("destinationGeofenceExternalId", tripOptions.destinationGeofenceExternalId)
                tripOptionsObj.putOpt("mode", Radar.stringForMode(tripOptions.mode))
                params.putOpt("tripOptions", tripOptionsObj)
            }
            if (location != null && options.syncGeofences != RadarTrackingOptions.RadarTrackingOptionsSyncGeofences.NONE) {
                params.putOpt("nearbyGeofences", true)
                params.putOpt("nearbyGeofencesLimit", options.syncGeofencesLimit)
            }
            if (beacons != null) {
                params.putOpt("beacons", RadarBeacon.toJson(beacons))
            }
            params.putOpt("locationAuthorization", RadarUtils.getLocationAuthorization(context))
            params.putOpt("locationAccuracyAuthorization", RadarUtils.getLocationAccuracyAuthorization(context))
            params.putOpt("notificationAuthorization", RadarUtils.getNotificationAuthorization(context))
            params.putOpt("trackingOptions", Radar.getTrackingOptions().toJson())
            val usingRemoteTrackingOptions = RadarSettings.getTracking(context) && RadarSettings.getRemoteTrackingOptions(context) != null
            params.putOpt("usingRemoteTrackingOptions", usingRemoteTrackingOptions)
            params.putOpt("locationServicesProvider", RadarSettings.getLocationServicesProvider(context))

            params.putOpt("verified", verified)
            if (verified) {
                params.putOpt("encrypted", encrypted)
                if (expectedCountryCode != null) {
                    params.putOpt("expectedCountryCode", expectedCountryCode)
                }
                if (expectedStateCode != null) {
                    params.putOpt("expectedStateCode", expectedStateCode)
                }
                if (expectedAddress != null) {
                    params.putOpt("expectedAddress", expectedAddress)
                }
                if (reason != null) {
                    params.putOpt("reason", reason)
                }
                if (transactionId != null) {
                    params.putOpt("transactionId", transactionId)
                }
                if (revealRiskId != null) {
                    params.put("revealRiskId", revealRiskId)
                }
                // The IP-only check that asked for this precise check (step-up).
                if (previousCheckId != null) {
                    params.put(PREVIOUS_CHECK_ID, previousCheckId)
                }
            }
            putApplicationParameters(params)

            // An IP-only check has no location, so it sends no motion or pressure data either.
            if (location != null) {
                if (Radar.getTrackingOptions().useMotion) {
                    locationMetadata.putOpt("motionActivityData", RadarState.getLastMotionActivity(context))
                    putMotionMetadata(locationMetadata, location)

                    params.putOpt("locationMetadata", locationMetadata)
                }
                if (Radar.getTrackingOptions().usePressure) {
                    if (RadarState.getLastPressure(context) != null) {
                        locationMetadata.putOpt("pressureHPa", RadarState.getLastPressure(context))
                    }
                }
            }

            if (locationMetadata.length() > 0) {
                params.putOpt("locationMetadata", locationMetadata)
            }
            params.putOpt("pushNotificationToken", RadarSettings.pushNotificationToken)

            // Include stored altitudeAdjustments from previous track responses
            val altitudeAdjustments = RadarState.getAltitudeAdjustments(context)
            if (altitudeAdjustments != null && altitudeAdjustments.length() > 0) {
                params.putOpt("altitudeAdjustments", altitudeAdjustments)
                logger.d("Including ${altitudeAdjustments.length()} altitude adjustments in track request")
            }
        } catch (e: JSONException) {
            callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)

            return
        }

        val path = "v1/track"
        val headers = headers(publishableKey)

        if (anonymous) {
            val usage = "track"
            this.getConfig(usage)
        }

        val batchingEnabled = (options.batchSize > 0 || options.batchInterval > 0)

        // Batching short-circuit: when batching is enabled and this track
        // call came from a source that can tolerate deferred delivery,
        // buffer the params instead of making the network call. We return
        // SUCCESS immediately; the buffered items will be flushed later,
        // either when batchSize is reached or when the batch timer fires.
        if (batchingEnabled &&
            // Skip batching for user-initiated (MANUAL) and in-app (FOREGROUND)
            // tracks, which need immediate network delivery and populated callbacks.
            source != RadarLocationSource.MANUAL_LOCATION &&
            source != RadarLocationSource.FOREGROUND_LOCATION
        ) {
            val batchParams = JSONObject(params.toString())

            Radar.addToBatch(batchParams, options)

            if (Radar.shouldFlushBatch(options)) {
                logger.d("Flushing batch: size limit reached")
                Radar.flushBatch()
            }

            RadarSettings.updateLastTrackedTime(context)
            parentSpan?.batched()
            callback?.onComplete(RadarStatus.SUCCESS)
            return
        }

        val hasReplays = Radar.hasReplays()
        // before we track, check if replays need to sync
        val replaying = options.replay == RadarTrackingOptions.RadarTrackingOptionsReplay.ALL && hasReplays && !verified
        if (replaying) {
            Radar.flushReplays(
                replayParams = params,
                callback = object : Radar.RadarTrackCallback {
                    override fun onComplete(status: RadarStatus, location: Location?, events: Array<RadarEvent>?, user: RadarUser?) {
                        // pass through flush replay onComplete for track callback
                        callback?.onComplete(status)
                    }
                },
                parentSpan = parentSpan
            )
            return
        }

        val span = parentSpan?.child("POST /v1/track", RadarSpanKind.CLIENT)

        apiHelper.request(
            context = context,
            method = "POST",
            path = path,
            headers = headers,
            params = params,
            sleep = true,
            extendedTimeout = false,
            stream = false,
            logPayload = true,
            verified = verified,
            verifiedHostOverride = verifiedHostOverride,
            prepareRequest = if (verified) {
                {
                    val prepared = preparedFraudPayload
                        ?: throw IllegalStateException("Failed to prepare fraud payload")
                    JSONObject(prepared.sealForRequest(path, params, headers))
                }
            } else {
                null
            },
            preparationFailureHandler = {
                // Local preparation failures bypass replay and offline processing.
                callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)
            },
            traceSpan = span,
            callback = object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        if (location == null) {
                            // An IP-only check has no location to replay or to generate offline events from.
                            failTrack(callback, status)
                            return
                        }

                        if (options.replay == RadarTrackingOptions.RadarTrackingOptionsReplay.ALL) {
                            val replayParams = JSONObject(params.toString())
                            if (verified) {
                                // This envelope is bound to the original track attempt and expires quickly.
                                // The replay endpoint does not decrypt it, so do not persist it.
                                replayParams.remove("fraudPayload")
                            }
                            replayParams.putOpt("replayed", true)
                            Radar.addReplay(replayParams)
                        } else if (options.replay == RadarTrackingOptions.RadarTrackingOptionsReplay.STOPS && stopped && !(source == RadarLocationSource.FOREGROUND_LOCATION || source == RadarLocationSource.BACKGROUND_LOCATION)) {
                            RadarState.setLastFailedStoppedLocation(context, location)
                        }

                        // Generate offline events (gated internally by offlineEventGenerationEnabled)
                        Radar.offlineEventManager.handleTrackFailure(location)

                        // Apply offline remote tracking options if useOfflineRTOUpdates is enabled
                        if (RadarSettings.getSdkConfiguration(context).useOfflineRTOUpdates) {
                            val offlineOptions = Radar.offlineEventManager.updateTrackingOptions(location)
                            if (offlineOptions != null) {
                                val offlineMeta = RadarMeta(offlineOptions, null)
                                locationManager.updateTrackingFromMeta(offlineMeta)
                            }
                        }

                        failTrack(callback, status)

                        return
                    }

                    // An IP-only check sends no location, so it does not reset the stop to replay or
                    // the time of the last location sync.
                    if (location != null) {
                        RadarState.setLastFailedStoppedLocation(context, null)
                    }
                    Radar.flushLogs()
                    sessionId?.let {
                        applyTraceSamplingDecision(it, res.optJSONObject("meta")?.optJSONObject("featureSettings"), after = parentSpan)
                    }
                    Radar.flushTraces(after = parentSpan)
                    if (location != null) {
                        RadarSettings.updateLastTrackedTime(context)
                    }

                    val config = RadarConfig.fromJson(res)

                    // An IP-only request (no location) is always verified.
                    if (verified || location == null) {
                        handleVerifiedResponse(res, config, location, requestedLevel, callback)
                    } else {
                        handleTrackResponse(res, config, location, callback)
                    }
                }
            }
        )
    }

    /** Handles a successful verified track response for each response format. */
    private fun handleVerifiedResponse(
        res: JSONObject,
        config: RadarConfig,
        location: Location?,
        requestedLevel: RadarVerificationLevel,
        callback: RadarTrackApiCallback?
    ) {
        when (RadarResponseFormat.fromJson(res.opt("format"))) {
            null -> {
                failTrack(callback, RadarStatus.ERROR_SERVER)
            }

            RadarResponseFormat.JWS -> {
                if (location == null) {
                    handleIpJwsResponse(res, config, callback)
                } else {
                    handleTrackResponse(res, config, location, callback)
                }
            }

            RadarResponseFormat.JWE -> handleTokenOnlyResponse(res, config, requestedLevel, callback)

            RadarResponseFormat.ID -> {
                if (Radar.isTrackingVerified()) {
                    Radar.stopTrackingVerified()
                    failTrack(
                        callback,
                        RadarStatus.ERROR_BAD_REQUEST,
                        "ID responses do not support startTrackingVerified()."
                    )
                } else {
                    handleTokenOnlyResponse(res, config, requestedLevel, callback)
                }
            }
        }
    }

    /** JWE and ID responses have only a token: no user, events, or state to process. */
    private fun handleTokenOnlyResponse(
        res: JSONObject,
        config: RadarConfig,
        requestedLevel: RadarVerificationLevel,
        callback: RadarTrackApiCallback?
    ) {
        val token = RadarVerifiedLocationToken.fromJson(res, requestedLevel)
        if (token == null) {
            failTrack(callback, RadarStatus.ERROR_SERVER)
            return
        }

        Radar.sendToken(token)

        callback?.onComplete(
            status = RadarStatus.SUCCESS,
            res = token.toJson(),
            config = config,
            token = token
        )
    }

    /**
     * A JWS response to an IP-only check: deliver the token and the events, but do not change
     * location, geofence, place, region, beacon, or trip state.
     */
    private fun handleIpJwsResponse(
        res: JSONObject,
        config: RadarConfig,
        callback: RadarTrackApiCallback?
    ) {
        val events = res.optJSONArray("events")?.let { eventsArr -> RadarEvent.fromJson(eventsArr) }
        val token = RadarVerifiedLocationToken.fromJson(res, RadarVerificationLevel.IP)
        if (events == null || token == null) {
            failTrack(callback, RadarStatus.ERROR_SERVER)
            return
        }

        // The user is optional: it is null when the response user has no location.
        val user = token.user
        if (events.isNotEmpty()) {
            Radar.sendEvents(events, user)
        }
        Radar.sendToken(token)

        callback?.onComplete(RadarStatus.SUCCESS, res, events, user, null, config, token)
    }

    /** Handles a successful track response that has a device location (all non-verified and precise JWS). */
    private fun handleTrackResponse(
        res: JSONObject,
        config: RadarConfig,
        location: Location,
        callback: RadarTrackApiCallback?
    ) {
        val events = res.optJSONArray("events")?.let { eventsArr ->
            RadarEvent.fromJson(eventsArr)
        }

        val user = res.optJSONObject("user")?.let { userObj ->
            // Extract and store altitudeAdjustments from user object
            val altitudeAdjustmentsObj = userObj.optJSONArray("altitudeAdjustments")
            if (altitudeAdjustmentsObj != null) {
                logger.d("Stored ${altitudeAdjustmentsObj.length()} altitude adjustments from track response")
            }
            RadarState.setAltitudeAdjustments(context, altitudeAdjustmentsObj)
            RadarUser.fromJson(userObj)
        }
        val nearbyGeofences = res.optJSONArray("nearbyGeofences")?.let { nearbyGeofencesArr ->
            RadarGeofence.fromJson(nearbyGeofencesArr)
        }
        val token = RadarVerifiedLocationToken.fromJson(res)

        if (user != null) {
            RadarState.setLastUser(context, user)
            val inGeofences = user.geofences != null && user.geofences.isNotEmpty()
            val atPlace = user.place != null
            val canExit = inGeofences || atPlace
            RadarState.setCanExit(context, canExit)

            val geofenceIds = mutableSetOf<String>()
            user.geofences?.forEach { geofence -> geofenceIds.add(geofence._id) }
            RadarState.setGeofenceIds(context, geofenceIds)

            val placeId = user.place?._id
            RadarState.setPlaceId(context, placeId)

            val regionIds = mutableSetOf<String>()
            user.country?.let { country -> regionIds.add(country._id) }
            user.state?.let { state -> regionIds.add(state._id) }
            user.dma?.let { dma -> regionIds.add(dma._id) }
            user.postalCode?.let { postalCode -> regionIds.add(postalCode._id) }
            RadarState.setRegionIds(context, regionIds)

            val beaconIds = mutableSetOf<String>()
            user.beacons?.forEach { beacon -> beacon._id?.let { _id -> beaconIds.add(_id) } }
            RadarState.setBeaconIds(context, beaconIds)
        }

        if (events != null && user != null) {
            RadarSettings.setId(context, user._id)

            if (user.trip != null) {
                RadarSettings.setTrip(context, user.trip)
            } else {
                RadarSettings.setTrip(context, null)
                val tripOptions = RadarSettings.getTripOptions(context)
                if (tripOptions != null) {
                    locationManager.restartPreviousTrackingOptions()
                    RadarSettings.setTripOptions(context, null)
                }
            }

            RadarSettings.setUserDebug(context, user.debug)

            Radar.sendLocation(location, user)

            if (events.isNotEmpty()) {
                Radar.sendEvents(events, user)
            }

            if (token != null) {
                Radar.sendToken(token)
            }

            val inAppMessages = res.optJSONArray("inAppMessages")?.let { inAppMessageObj ->
                RadarInAppMessage.fromJsonArray(inAppMessageObj)
            }
            if (inAppMessages != null) {
                Radar.showInAppMessages(inAppMessages)
            }

            callback?.onComplete(RadarStatus.SUCCESS, res, events, user, nearbyGeofences, config, token)

            return
        }

        failTrack(callback, RadarStatus.ERROR_SERVER)
    }

    internal fun revealRisk(
        preparedFraudPayload: RadarPreparedFraudPayload,
        verifiedHostOverride: String? = null,
        callback: (
            status: RadarStatus,
            result: RadarRevealRiskToken?
        ) -> Unit
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback(RadarStatus.ERROR_PUBLISHABLE_KEY, null)
            return
        }

        val params = JSONObject()

        try {
            putDeviceParameters(params)
            putUserParameters(params)
            putApplicationParameters(params)
        } catch (e: JSONException) {
            logger.e("Error while processing RevealRisk parameters", Radar.RadarLogType.SDK_ERROR, e)
            callback(RadarStatus.ERROR_BAD_REQUEST, null)
            return
        }

        val path = "v1/reveal/risk"
        val headers = headers(publishableKey)

        apiHelper.request(
            context = context,
            method = "POST",
            path = path,
            headers = headers,
            params = params,
            sleep = false,
            extendedTimeout = false,
            stream = false,
            logPayload = true,
            verified = true,
            verifiedHostOverride = verifiedHostOverride,
            prepareRequest = {
                JSONObject(preparedFraudPayload.sealForRequest(path, params, headers))
            },
            callback = object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        Radar.sendError(status)
                        callback(status, null)
                        return
                    }

                    val result = RadarRevealRiskToken.fromJson(res)

                    if (result != null) {
                        callback(RadarStatus.SUCCESS, result)
                    } else {
                        callback(RadarStatus.ERROR_SERVER, null)
                    }
                }
            }
        )
    }

    internal fun verifyEvent(eventId: String, verification: RadarEventVerification, verifiedPlaceId: String? = null) {
        val publishableKey = RadarSettings.getPublishableKey(context) ?: return

        val params = JSONObject()
        params.putOpt("verification", verification)
        params.putOpt("verifiedPlaceId", verifiedPlaceId)

        val path = "v1/events/$eventId/verification"
        val headers = headers(publishableKey)

        apiHelper.request(context, "PUT", path, headers, params, false)
    }

    internal fun createTrip(options: RadarTripOptions?, callback: RadarTripApiCallback?) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val externalId = options?.externalId
        if (externalId == null) {
            callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)

            return
        }

        val params = JSONObject()
        params.putOpt("userId", RadarSettings.getUserId(context))
        params.putOpt("externalId", externalId)
        if (options.metadata != null) {
            params.putOpt("metadata", options.metadata)
        }
        if (options.destinationGeofenceTag != null) {
            params.putOpt("destinationGeofenceTag", options.destinationGeofenceTag)
        }
        if (options.destinationGeofenceExternalId != null) {
            params.putOpt("destinationGeofenceExternalId", options.destinationGeofenceExternalId)
        }
        params.putOpt("mode", Radar.stringForMode(options.mode))
        params.putOpt("scheduledArrivalAt", RadarUtils.dateToISOString(options.scheduledArrivalAt))
        if (options.approachingThreshold > 0) {
            params.put("approachingThreshold", options.approachingThreshold)
        }

        options.legs?.let { legs ->
            if (legs.isNotEmpty()) {
                params.putOpt("legs", RadarTripLeg.toJson(legs))
            }
        }

        val path = "v1/trips"

        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "POST",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback?.onComplete(status)

                        return
                    }

                    val trip = res.optJSONObject("trip")?.let { tripObj ->
                        RadarTrip.fromJson(tripObj)
                    }
                    val events = res.optJSONArray("events")?.let { eventsArr ->
                        RadarEvent.fromJson(eventsArr)
                    }

                    if (events != null && events.isNotEmpty()) {
                        Radar.sendEvents(events)
                    }

                    callback?.onComplete(RadarStatus.SUCCESS, res, trip, events)
                }
            }
        )
    }

    internal fun updateTrip(options: RadarTripOptions?, status: RadarTrip.RadarTripStatus?, callback: RadarTripApiCallback?) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val externalId = options?.externalId
        if (externalId == null) {
            callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)

            return
        }

        val params = JSONObject()
        params.putOpt("userId", RadarSettings.getUserId(context))
        if (status != null && status != RadarTrip.RadarTripStatus.UNKNOWN) {
            params.putOpt("status", Radar.stringForTripStatus(status))
        }
        if (options.metadata != null) {
            params.putOpt("metadata", options.metadata)
        }
        if (options.destinationGeofenceTag != null) {
            params.putOpt("destinationGeofenceTag", options.destinationGeofenceTag)
        }
        if (options.destinationGeofenceExternalId != null) {
            params.putOpt("destinationGeofenceExternalId", options.destinationGeofenceExternalId)
        }
        params.putOpt("mode", Radar.stringForMode(options.mode))
        params.putOpt("scheduledArrivalAt", RadarUtils.dateToISOString(options.scheduledArrivalAt))
        if (options.approachingThreshold > 0) {
            params.put("approachingThreshold", options.approachingThreshold)
        }

        options.legs?.let { legs ->
            if (legs.isNotEmpty()) {
                params.putOpt("legs", RadarTripLeg.toJson(legs))
            }
        }

        val path = "v1/trips/$externalId/update"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "PATCH",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback?.onComplete(status)

                        return
                    }

                    val trip = res.optJSONObject("trip")?.let { tripObj ->
                        RadarTrip.fromJson(tripObj)
                    }
                    val events = res.optJSONArray("events")?.let { eventsArr ->
                        RadarEvent.fromJson(eventsArr)
                    }

                    if (events != null && events.isNotEmpty()) {
                        Radar.sendEvents(events)
                    }

                    callback?.onComplete(RadarStatus.SUCCESS, res, trip, events)
                }
            }
        )
    }

    internal fun updateTripLeg(tripId: String, legId: String, status: RadarTripLeg.RadarTripLegStatus, callback: RadarTripLegApiCallback?) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)
            return
        }

        if (tripId.isEmpty() || legId.isEmpty()) {
            callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)
            return
        }

        val params = JSONObject()
        params.putOpt("status", RadarTripLeg.stringForStatus(status))

        val path = "v1/trips/$tripId/legs/$legId"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "PATCH",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback?.onComplete(status)
                        return
                    }

                    val trip = res.optJSONObject("trip")?.let { RadarTrip.fromJson(it) }
                    val leg = res.optJSONObject("leg")?.let { RadarTripLeg.fromJson(it) }
                    val events = res.optJSONArray("events")?.let { RadarEvent.fromJson(it) }

                    if (events != null && events.isNotEmpty()) {
                        Radar.sendEvents(events)
                    }

                    callback?.onComplete(RadarStatus.SUCCESS, res, trip, leg, events)
                }
            }
        )
    }

    internal fun reorderTripLegs(tripId: String, legIds: Array<String>, callback: RadarTripApiCallback?) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback?.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)
            return
        }

        if (tripId.isEmpty() || legIds.isEmpty()) {
            callback?.onComplete(RadarStatus.ERROR_BAD_REQUEST)
            return
        }

        val params = JSONObject()
        val legsArray = JSONArray()
        legIds.forEach { legsArray.put(it) }
        params.putOpt("legs", legsArray)

        val path = "v1/trips/$tripId/legs"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "PUT",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback?.onComplete(status)
                        return
                    }

                    val trip = res.optJSONObject("trip")?.let { RadarTrip.fromJson(it) }
                    val events = res.optJSONArray("events")?.let { RadarEvent.fromJson(it) }

                    if (events != null && events.isNotEmpty()) {
                        Radar.sendEvents(events)
                    }

                    callback?.onComplete(RadarStatus.SUCCESS, res, trip, events)
                }
            }
        )
    }

    internal fun getContext(
        location: Location,
        callback: RadarContextApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("coordinates=${location.latitude},${location.longitude}")

        val path = "v1/context?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val context = res.optJSONObject("context")?.let { contextObj ->
                        RadarContext.fromJson(contextObj)
                    }
                    if (context != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, context)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun searchPlaces(
        location: Location,
        radius: Int,
        chains: Array<String>?,
        chainMetadata: Map<String, String>?,
        categories: Array<String>?,
        groups: Array<String>?,
        countryCodes: Array<String>?,
        limit: Int?,
        callback: RadarSearchPlacesApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("near=${location.latitude},${location.longitude}")
        queryParams.append("&radius=$radius")
        queryParams.append("&limit=$limit")
        if (chains?.isNotEmpty() == true) {
            queryParams.append("&chains=${chains.joinToString(separator = ",")}")
        }
        if (categories?.isNotEmpty() == true) {
            queryParams.append("&categories=${categories.joinToString(separator = ",")}")
        }
        if (groups?.isNotEmpty() == true) {
            queryParams.append("&groups=${groups.joinToString(separator = ",")}")
        }

        if (countryCodes?.isNotEmpty() == true) {
            queryParams.append("&country=${countryCodes.joinToString(separator = ",")}")
        }

        chainMetadata?.entries?.forEach {
            queryParams.append("&chainMetadata[${it.key}]=\"${it.value}\"")
        }

        val path = "v1/search/places?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val places = res.optJSONArray("places")?.let { placesArr ->
                        RadarPlace.fromJson(placesArr)
                    }
                    if (places != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, places)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun searchGeofences(
        location: Location,
        radius: Int?,
        tags: Array<String>?,
        metadata: JSONObject?,
        limit: Int?,
        includeGeometry: Boolean?,
        callback: RadarSearchGeofencesApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("near=${location.latitude},${location.longitude}")
        if (radius != null) {
            queryParams.append("&radius=$radius")
        }
        queryParams.append("&limit=$limit")
        if (tags?.isNotEmpty() == true) {
            queryParams.append("&tags=${tags.joinToString(separator = ",")}")
        }
        metadata?.keys()?.forEach { key ->
            val value = metadata.get(key)
            queryParams.append("&metadata[$key]=$value")
        }

        if (includeGeometry != null) {
            queryParams.append("&includeGeometry=$includeGeometry")
        }

        val path = "v1/search/geofences?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val geofences = res.optJSONArray("geofences")?.let { geofencesArr ->
                        RadarGeofence.fromJson(geofencesArr)
                    }
                    if (geofences != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, geofences)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun searchBeacons(
        location: Location,
        radius: Int,
        limit: Int?,
        callback: RadarSearchBeaconsApiCallback,
        cache: Boolean,
        parentSpan: RadarTraceSpan? = null
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        if (cache && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val lastBeacons = RadarState.getLastBeacons(context)
            val lastBeaconUUIDs = RadarState.getLastBeaconUUIDs(context)
            val lastBeaconUIDs = RadarState.getLastBeaconUIDs(context)

            logger.d("Using cached search beacons response | lastBeaconUUIDs = ${lastBeaconUUIDs?.joinToString(",")}; lastBeaconUIDs = ${lastBeaconUIDs?.joinToString(",")}")

            callback.onComplete(RadarStatus.SUCCESS, null, lastBeacons, lastBeaconUUIDs, lastBeaconUIDs)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("near=${location.latitude},${location.longitude}")
        queryParams.append("&radius=$radius")
        queryParams.append("&limit=$limit")
        queryParams.append("&installId=${RadarSettings.getInstallId(context)}")

        val path = "v1/search/beacons?$queryParams"
        val headers = headers(publishableKey)
        val span = parentSpan?.child("GET /v1/search/beacons", RadarSpanKind.CLIENT)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        var lastBeacons: Array<RadarBeacon>? = null
                        var lastBeaconUUIDs: Array<String>? = null
                        var lastBeaconUIDs: Array<String>? = null

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            lastBeacons = RadarState.getLastBeacons(context)
                            lastBeaconUUIDs = RadarState.getLastBeaconUUIDs(context)
                            lastBeaconUIDs = RadarState.getLastBeaconUIDs(context)
                        }

                        callback.onComplete(status, res, lastBeacons, lastBeaconUUIDs, lastBeaconUIDs)

                        return
                    }

                    val beacons = res.optJSONArray("beacons")?.let { beaconsArr ->
                        RadarBeacon.fromJson(beaconsArr)
                    }

                    val uuids = res.optJSONObject("meta")?.optJSONObject("settings")?.optJSONObject("beacons")?.optJSONArray("uuids")?.let { uuids ->
                        Array(uuids.length()) { index ->
                            uuids.getString(index)
                        }.filter { uuid -> uuid.isNotEmpty() }.toTypedArray()
                    }

                    val uids = res.optJSONObject("meta")?.optJSONObject("settings")?.optJSONObject("beacons")?.optJSONArray("uids")?.let { uids ->
                        Array(uids.length()) { index ->
                            uids.getString(index)
                        }.filter { uid -> uid.isNotEmpty() }.toTypedArray()
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        RadarState.setLastBeacons(context, beacons)
                        RadarState.setLastBeaconUUIDs(context, uuids)
                        RadarState.setLastBeaconUIDs(context, uids)
                    }

                    callback.onComplete(RadarStatus.SUCCESS, res, beacons, uuids, uids)
                }
            },
            traceSpan = span
        )
    }

    internal fun autocomplete(
        query: String,
        near: Location? = null,
        layers: Array<String>? = null,
        limit: Int? = null,
        country: String? = null,
        mailable: Boolean? = null,
        sessionToken: String? = null,
        callback: RadarGeocodeApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("query=$query")
        if (near != null) {
            queryParams.append("&near=${near.latitude},${near.longitude}")
        }
        if (layers?.isNotEmpty() == true) {
            queryParams.append("&layers=${layers.joinToString(separator = ",")}")
        }
        queryParams.append("&limit=$limit")
        if (country != null) {
            queryParams.append("&country=$country")
        }
        if (mailable != null) {
            queryParams.append("&mailable=$mailable")
        }
        // Sessions only apply to autocomplete for now. RadarAutocompleteSession is the only caller
        // that supplies a token.
        if (sessionToken != null) {
            queryParams.append("&sessionToken=$sessionToken")
        }

        val path = "v1/search/autocomplete?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val addresses = res.optJSONArray("addresses")?.let { addressesArr ->
                        RadarAddress.fromJson(addressesArr)
                    }
                    if (addresses != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, addresses)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun selectAutocompleteAddress(
        resultId: String,
        callback: RadarAutocompleteSelectApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val params = JSONObject()
        params.putOpt("resultId", resultId)

        val path = "v1/search/autocomplete/select"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "POST",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS) {
                        callback.onComplete(status)

                        return
                    }

                    // 204 with no body unless the response carries an enriched address.
                    val address = res?.optJSONObject("address")?.let { addressObj ->
                        RadarAutocompleteEnrichedAddress.fromJson(addressObj)
                    }

                    callback.onComplete(RadarStatus.SUCCESS, res, address)
                }
            }
        )
    }

    internal fun validateAddress(
        request: RadarValidateAddressRequest,
        callback: RadarValidateAddressAPICallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val fields = mutableListOf(
            "countryCode" to request.countryCode,
            "stateCode" to request.stateCode,
            "city" to request.city,
            "postalCode" to request.postalCode
        )
        // The API rejects requests that contain both forms
        when (val line = request.line) {
            is RadarValidateAddressRequest.Line.StreetAndNumber -> {
                fields += "street" to line.street
                fields += "number" to line.number
            }

            is RadarValidateAddressRequest.Line.Label -> fields += "addressLabel" to line.label
        }

        val missing = fields.firstOrNull { (_, value) -> value.isEmpty() }
        if (missing != null) {
            logger.e("validateAddress() requires ${missing.first}")
            callback.onComplete(RadarStatus.ERROR_BAD_REQUEST)

            return
        }

        // appendQueryParameter encodes each value, so &, = and + stay part of it; RadarApiHelper appends the path as already encoded
        val query = Uri.Builder()
        fields.forEach { (name, value) -> query.appendQueryParameter(name, value) }
        if (!request.unit.isNullOrEmpty()) {
            query.appendQueryParameter("unit", request.unit)
        }

        val path = "v1/addresses/validate?${query.build().encodedQuery}"

        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val address = res.optJSONObject("address")?.let { address ->
                        RadarAddress.fromJson(address)
                    }

                    val result = res.optJSONObject("result")
                    val verificationStatus = when (result?.optString("verificationStatus")) {
                        "verified" -> RadarAddressVerificationStatus.VERIFIED
                        "partially verified" -> RadarAddressVerificationStatus.PARTIALLY_VERIFIED
                        "ambiguous" -> RadarAddressVerificationStatus.AMBIGUOUS
                        "unverified" -> RadarAddressVerificationStatus.UNVERIFIED
                        else -> RadarAddressVerificationStatus.NONE
                    }

                    if (address != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, address, verificationStatus)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun geocode(
        query: String,
        layers: Array<String>? = null,
        countries: Array<String>? = null,
        callback: RadarGeocodeApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("query=$query")
        if (layers?.isNotEmpty() == true) {
            queryParams.append("&layers=${layers.joinToString(separator = ",")}")
        }
        if (countries?.isNotEmpty() == true) {
            queryParams.append("&country=${countries.joinToString(separator = ",")}")
        }

        val path = "v1/geocode/forward?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val addresses = res.optJSONArray("addresses")?.let { addressesArr ->
                        RadarAddress.fromJson(addressesArr)
                    }
                    if (addresses != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, addresses)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun reverseGeocode(
        location: Location,
        layers: Array<String>? = null,
        callback: RadarGeocodeApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("coordinates=${location.latitude},${location.longitude}")

        if (layers?.isNotEmpty() == true) {
            queryParams.append("&layers=${layers.joinToString(separator = ",")}")
        }

        val path = "v1/geocode/reverse?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val addresses = res.optJSONArray("addresses")?.let { addressesArr ->
                        RadarAddress.fromJson(addressesArr)
                    }
                    if (addresses != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, addresses)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun ipGeocode(
        callback: RadarIpGeocodeApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val path = "v1/geocode/ip"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status, throwable = throwable)

                        return
                    }

                    val address: RadarAddress? = res.optJSONObject("address")?.let { addressObj ->
                        RadarAddress.fromJson(addressObj)
                    }
                    val proxy = res.optBoolean("proxy")

                    if (address != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, address, proxy)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun getDistance(
        origin: Location,
        destination: Location,
        modes: EnumSet<Radar.RadarRouteMode>,
        units: Radar.RadarRouteUnits,
        geometryPoints: Int,
        callback: RadarDistanceApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("origin=${origin.latitude},${origin.longitude}")
        queryParams.append("&destination=${destination.latitude},${destination.longitude}")
        val modesList = mutableListOf<String>()
        if (modes.contains(Radar.RadarRouteMode.FOOT)) {
            modesList.add("foot")
        }
        if (modes.contains(Radar.RadarRouteMode.BIKE)) {
            modesList.add("bike")
        }
        if (modes.contains(Radar.RadarRouteMode.CAR)) {
            modesList.add("car")
        }
        if (modes.contains(Radar.RadarRouteMode.TRUCK)) {
            modesList.add("truck")
        }
        if (modes.contains(Radar.RadarRouteMode.MOTORBIKE)) {
            modesList.add("motorbike")
        }
        queryParams.append("&modes=${modesList.joinToString(",")}")
        if (units == Radar.RadarRouteUnits.METRIC) {
            queryParams.append("&units=metric")
        } else {
            queryParams.append("&units=imperial")
        }
        if (geometryPoints > 1) {
            queryParams.append("&geometryPoints=$geometryPoints")
        }
        queryParams.append("&geometry=linestring")

        val path = "v1/route/distance?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val routes = res.optJSONObject("routes")?.let { routesObj ->
                        RadarRoutes.fromJson(routesObj)
                    }
                    if (routes != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, routes)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun getMatrix(
        origins: Array<Location>,
        destinations: Array<Location>,
        mode: Radar.RadarRouteMode,
        units: Radar.RadarRouteUnits,
        callback: RadarMatrixApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val queryParams = StringBuilder()
        queryParams.append("origins=")
        for (i in origins.indices) {
            queryParams.append("${origins[i].latitude},${origins[i].longitude}")
            if (i < origins.size - 1) {
                queryParams.append("|")
            }
        }
        queryParams.append("&destinations=")
        for (i in destinations.indices) {
            queryParams.append("${destinations[i].latitude},${destinations[i].longitude}")
            if (i < destinations.size - 1) {
                queryParams.append("|")
            }
        }
        if (mode == Radar.RadarRouteMode.FOOT) {
            queryParams.append("&mode=foot")
        } else if (mode == Radar.RadarRouteMode.BIKE) {
            queryParams.append("&mode=bike")
        } else if (mode == Radar.RadarRouteMode.CAR) {
            queryParams.append("&mode=car")
        } else if (mode == Radar.RadarRouteMode.TRUCK) {
            queryParams.append("&mode=truck")
        } else if (mode == Radar.RadarRouteMode.MOTORBIKE) {
            queryParams.append("&mode=motorbike")
        }
        if (units == Radar.RadarRouteUnits.METRIC) {
            queryParams.append("&units=metric")
        } else {
            queryParams.append("&units=imperial")
        }

        val path = "v1/route/matrix?$queryParams"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "GET",
            path,
            headers,
            null,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val matrix = res.optJSONArray("matrix")?.let { matrixObj ->
                        RadarRouteMatrix.fromJson(matrixObj)
                    }
                    if (matrix != null) {
                        callback.onComplete(RadarStatus.SUCCESS, res, matrix)

                        return
                    }

                    callback.onComplete(RadarStatus.ERROR_SERVER)
                }
            }
        )
    }

    internal fun sendEvent(
        name: String,
        metadata: JSONObject?,
        campaign: String?,
        callback: RadarSendEventApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)

            return
        }

        val params = JSONObject()
        try {
            params.putOpt("id", RadarSettings.getId(context))
            params.putOpt("installId", RadarSettings.getInstallId(context))
            params.putOpt("userId", RadarSettings.getUserId(context))
            params.putOpt("deviceId", RadarUtils.getDeviceId(context))
            params.putOpt("type", name)
            params.putOpt("metadata", metadata)
            params.putOpt("campaign", campaign)
        } catch (e: JSONException) {
            callback.onComplete(RadarStatus.ERROR_BAD_REQUEST)

            return
        }

        val path = "v1/events"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "POST",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)

                        return
                    }

                    val conversionEvent = res.optJSONObject("event")?.let { eventObj ->
                        RadarEvent.fromJson(eventObj)
                    }

                    if (conversionEvent == null) {
                        callback.onComplete(RadarStatus.ERROR_SERVER)

                        return
                    }

                    callback.onComplete(RadarStatus.SUCCESS, res, conversionEvent)
                }
            }
        )
    }

    internal fun loadImage(
        imageUrl: String,
        callback: RadarApiHelper.RadarImageApiCallback
    ) {
        if (imageUrl.isEmpty()) {
            callback.onComplete(RadarStatus.ERROR_BAD_REQUEST)
            return
        }

        val finalUrl = if (!imageUrl.startsWith("http")) {
            RadarSettings.getPublishableKey(context) ?: run {
                callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)
                return
            }
            "v1/assets/$imageUrl"
        } else {
            imageUrl
        }

        val headers = if (!imageUrl.startsWith("http")) {
            val publishableKey = RadarSettings.getPublishableKey(context)
            headers(publishableKey ?: "")
        } else {
            emptyMap()
        }

        apiHelper.requestImage(context, "GET", finalUrl, headers, callback)
    }

    internal fun fetchSyncRegion(
        latitude: Double,
        longitude: Double,
        callback: RadarSyncRegionApiCallback
    ) {
        val publishableKey = RadarSettings.getPublishableKey(context)
        if (publishableKey == null) {
            callback.onComplete(RadarStatus.ERROR_PUBLISHABLE_KEY)
            return
        }

        val params = JSONObject()
        try {
            params.put("latitude", latitude)
            params.put("longitude", longitude)
            RadarSettings.getUserId(context)?.let { params.put("userId", it) }
        } catch (e: JSONException) {
            callback.onComplete(RadarStatus.ERROR_BAD_REQUEST)
            return
        }

        val path = "v1/sync/region"
        val headers = headers(publishableKey)

        apiHelper.request(
            context,
            "POST",
            path,
            headers,
            params,
            false,
            object : RadarApiHelper.RadarApiCallback {
                override fun onComplete(status: RadarStatus, res: JSONObject?, throwable: Throwable?) {
                    if (status != RadarStatus.SUCCESS || res == null) {
                        callback.onComplete(status)
                        return
                    }

                    val geofences = RadarGeofence.fromJson(res.optJSONArray("geofences"))
                    val places = RadarPlace.fromJson(res.optJSONArray("places"))
                    val beacons = RadarBeacon.fromJson(res.optJSONArray("beacons"))

                    var regionCenter: RadarCoordinate? = null
                    var regionRadius: Double? = null
                    res.optJSONObject("region")?.let { regionObj ->
                        val lat = regionObj.optDouble("latitude")
                        val lng = regionObj.optDouble("longitude")
                        val radius = regionObj.optDouble("radius")
                        if (!lat.isNaN() && !lng.isNaN() && !radius.isNaN() && radius > 0) {
                            regionCenter = RadarCoordinate(lat, lng)
                            regionRadius = radius
                        }
                    }

                    callback.onComplete(RadarStatus.SUCCESS, geofences, places, beacons, regionCenter, regionRadius)
                }
            }
        )
    }

    /** Sends [status] to the receiver as an error, then completes the track [callback] with it. */
    private fun failTrack(callback: RadarTrackApiCallback?, status: RadarStatus, message: String? = null) {
        Radar.sendError(status, message)
        callback?.onComplete(status)
    }

    /** Writes the device location fields of a track request. An IP-only request has none of them. */
    private fun putLocationParameters(
        params: JSONObject,
        locationMetadata: JSONObject,
        location: Location,
        foreground: Boolean
    ) {
        params.putOpt("latitude", location.latitude)
        params.putOpt("longitude", location.longitude)
        var accuracy = location.accuracy
        if (!location.hasAccuracy() || location.accuracy.isNaN() || accuracy <= 0) {
            accuracy = 1F
        }
        params.putOpt("accuracy", accuracy)
        if (location.hasSpeed() && !location.speed.isNaN()) {
            params.putOpt("speed", location.speed)
        }
        if (location.hasBearing() && !location.bearing.isNaN()) {
            params.putOpt("course", location.bearing)
        }

        if (location.hasAltitude() && !location.altitude.isNaN()) {
            params.putOpt("altitude", location.getAltitude())
            locationMetadata.putOpt("altitude", location.getAltitude())
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (location.hasVerticalAccuracy() && !location.verticalAccuracyMeters.isNaN()) {
                params.putOpt("verticalAccuracy", location.verticalAccuracyMeters)
            }
            if (location.hasSpeedAccuracy() && !location.speedAccuracyMetersPerSecond.isNaN()) {
                params.putOpt("speedAccuracy", location.speedAccuracyMetersPerSecond)
            }
            if (location.hasBearingAccuracy() && !location.bearingAccuracyDegrees.isNaN()) {
                params.putOpt("courseAccuracy", location.bearingAccuracyDegrees)
            }
        }
        val nowMs = SystemClock.elapsedRealtimeNanos() / 1000000
        val locationMs = location.elapsedRealtimeNanos / 1000000
        val updatedAtMsDiff = (nowMs - locationMs)
        if (RadarSettings.getSdkConfiguration(context).useForegroundLocationUpdatedAtMsDiff || !foreground) {
            params.putOpt("updatedAtMsDiff", updatedAtMsDiff)
        }
        params.putOpt("locationMs", locationMs)
    }

    private fun putMotionMetadata(locationMetadata: JSONObject, location: Location) {
        if (location.hasSpeed() && !location.speed.isNaN()) {
            locationMetadata.putOpt("speed", location.speed)
        }
        if (location.hasBearing() && !location.bearing.isNaN()) {
            locationMetadata.putOpt("bearing", location.bearing)
        }
    }

    private fun putUserParameters(params: JSONObject, sessionId: String = RadarSettings.getSessionId(context)) {
        params.putOpt("id", RadarSettings.getId(context))
        params.putOpt("installId", RadarSettings.getInstallId(context))
        params.putOpt("userId", RadarSettings.getUserId(context))
        params.putOpt("deviceId", RadarUtils.getDeviceId(context))
        params.putOpt("description", RadarSettings.getDescription(context))
        params.putOpt("metadata", RadarSettings.getMetadata(context))
        params.putOpt("sessionId", sessionId)
        val tags = RadarSettings.getTags(context)
        if (!tags.isNullOrEmpty()) {
            params.putOpt("userTags", JSONArray(tags.toList()))
        }
    }

    private fun putDeviceParameters(params: JSONObject) {
        params.putOpt("sdkVersion", RadarUtils.SDK_VERSION)
        params.putOpt("deviceModel", RadarUtils.deviceModel)
        params.putOpt("deviceOS", RadarUtils.deviceOS)
        params.putOpt("deviceType", RadarUtils.DEVICE_TYPE)
        params.putOpt("deviceMake", RadarUtils.deviceMake)
        params.putOpt("country", RadarUtils.country)
        params.putOpt("timeZoneOffset", RadarUtils.timeZoneOffset)

        params.putOpt("lang", RadarSettings.getUserLanguage(context))
        if (RadarSettings.isXPlatform(context)) {
            params.putOpt("xPlatformType", RadarSettings.getXPlatformSDKType(context))
            params.putOpt("xPlatformSDKVersion", RadarSettings.getXPlatformSDKVersion(context))
        } else {
            params.putOpt("xPlatformType", RadarUtils.NATIVE_X_PLATFORM_SDK_TYPE)
        }
    }

    private fun putApplicationParameters(params: JSONObject) {
        params.putOpt("appId", context.packageName)
        try {
            params.putOpt("appName", context.applicationInfo.loadLabel(context.packageManager).toString())
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            params.putOpt("appVersion", packageInfo.versionName)
            val appBuild = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            params.putOpt("appBuild", appBuild)
        } catch (error: Exception) {
            logger.e("Error putting application information into parameters.", Radar.RadarLogType.NONE, error)
        }
    }
}
