package io.radar.sdk

import io.radar.sdk.model.RadarVerificationLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarTrackVerifiedOptionsTest {

    @Test
    fun defaultsMatchTheExistingTrackVerifiedDefaults() {
        val options = RadarTrackVerifiedOptions()

        assertFalse(options.beacons)
        assertEquals(RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.MEDIUM, options.desiredAccuracy)
        assertNull(options.reason)
        assertNull(options.transactionId)
        assertEquals(RadarVerificationLevel.PRECISE, options.verificationLevel)
        assertEquals(options, RadarTrackVerifiedOptions.builder().build())
    }

    @Test
    fun builderSetsEveryField() {
        val options = RadarTrackVerifiedOptions.builder()
            .beacons(true)
            .desiredAccuracy(RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.HIGH)
            .reason("reason")
            .transactionId("transaction")
            .verificationLevel(RadarVerificationLevel.IP)
            .build()

        assertTrue(options.beacons)
        assertEquals(RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.HIGH, options.desiredAccuracy)
        assertEquals("reason", options.reason)
        assertEquals("transaction", options.transactionId)
        assertEquals(RadarVerificationLevel.IP, options.verificationLevel)
        assertEquals(
            RadarTrackVerifiedOptions(
                beacons = true,
                desiredAccuracy = RadarTrackingOptions.RadarTrackingOptionsDesiredAccuracy.HIGH,
                reason = "reason",
                transactionId = "transaction",
                verificationLevel = RadarVerificationLevel.IP
            ),
            options
        )
    }
}
