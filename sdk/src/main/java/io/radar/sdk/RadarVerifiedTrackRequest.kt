package io.radar.sdk

/**
 * The fields that only a verified track request sends. A track request without one is not verified.
 */
internal data class RadarVerifiedTrackRequest(
    val preparedFraudPayload: RadarPreparedFraudPayload?,
    val expectedCountryCode: String? = null,
    val expectedStateCode: String? = null,
    val expectedAddress: String? = null,
    val reason: String? = null,
    val transactionId: String? = null,
    val revealRiskId: String? = null,
    // The verified host to send the request to, after the config request failed over to it.
    val verifiedHostOverride: String? = null,
    // The IP-only check that asked for this precise check (step-up).
    val previousCheckId: String? = null
)
