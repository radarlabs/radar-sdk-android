package io.radar.sdk

import io.radar.sdk.model.RadarVerificationLevel

/**
 * Options for [Radar.trackVerified].
 *
 * @param[beacons] A boolean indicating whether to range beacons. Ignored in an IP-only check.
 * @param[desiredAccuracy] The desired accuracy. Ignored in an IP-only check.
 * @param[reason] An optional reason, displayed in the dashboard and reports.
 * @param[transactionId] An optional transaction ID, displayed in the dashboard and reports.
 * @param[verificationLevel] The level of check to run. [RadarVerificationLevel.PRECISE] (the default)
 * always uses the device location. [RadarVerificationLevel.IP] uses the device location when the app
 * already has location permission and location services are on; otherwise it runs an IP-only check,
 * with no location request and no permission prompt. An IP-only check ignores [beacons] and
 * [desiredAccuracy]. The token's `verificationLevel` tells which check ran.
 */
data class RadarTrackVerifiedOptions(
    val beacons: Boolean = false,
    val desiredAccuracy: RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy =
        RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.MEDIUM,
    val reason: String? = null,
    val transactionId: String? = null,
    val verificationLevel: RadarVerificationLevel = RadarVerificationLevel.PRECISE
) {
    class Builder {
        private var beacons: Boolean = false
        private var desiredAccuracy: RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy =
            RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.MEDIUM
        private var reason: String? = null
        private var transactionId: String? = null
        private var verificationLevel: RadarVerificationLevel = RadarVerificationLevel.PRECISE

        fun beacons(beacons: Boolean) = apply { this.beacons = beacons }
        fun desiredAccuracy(desiredAccuracy: RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy) = apply { this.desiredAccuracy = desiredAccuracy }
        fun reason(reason: String?) = apply { this.reason = reason }
        fun transactionId(transactionId: String?) = apply { this.transactionId = transactionId }
        fun verificationLevel(verificationLevel: RadarVerificationLevel) = apply { this.verificationLevel = verificationLevel }

        fun build() = RadarTrackVerifiedOptions(
            beacons = beacons,
            desiredAccuracy = desiredAccuracy,
            reason = reason,
            transactionId = transactionId,
            verificationLevel = verificationLevel
        )
    }

    companion object {
        @JvmStatic
        fun builder() = Builder()
    }
}
