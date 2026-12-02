package io.radar.sdk.helpers

import android.location.Location
import org.json.JSONObject

// Test data and checks that the trackVerified tests share.

/** A location in New York with 65 m accuracy, read now. */
internal fun testLocation(): Location = Location("RadarSDK").apply {
    latitude = 40.78382
    longitude = -73.97536
    accuracy = 65f
    time = System.currentTimeMillis()
}

/** A JWS track response with a token. An IP-only check needs the token. */
internal fun trackResponseWithToken(id: String? = null, passed: Boolean = true): JSONObject = RadarTestUtils.jsonObjectFromResource("/track.json")!!
    .apply { id?.let { put("_id", it) } }
    .put("token", "verified-token")
    .put("expiresAt", "2030-01-01T00:00:00.000Z")
    .put("expiresIn", 90)
    .put("passed", passed)

/** The plaintext body of the last verified track request, as the fraud SDK sealed it. */
internal fun RadarSDKFraudMock.lastSealedBody(): JSONObject = JSONObject(lastHandle!!.sealOptions.single()["body"] as String)
