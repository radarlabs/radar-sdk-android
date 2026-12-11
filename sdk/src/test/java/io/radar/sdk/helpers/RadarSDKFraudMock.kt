package io.radar.sdk.helpers

import android.content.Context
import android.location.Location
import io.radar.sdk.Radar
import io.radar.sdk.RadarLogger
import io.radar.sdk.RadarPreparedFraudPayload
import io.radar.sdk.RadarSDKFraud

internal class RadarSDKFraudMock : RadarSDKFraud() {

    internal var mockStatus: Radar.RadarStatus = Radar.RadarStatus.SUCCESS

    internal var mockPayload: String = """{"encv":1}"""

    // When true, the preparation calls back with mockStatus and no payload, as a failed preparation does.
    internal var mockPayloadMissing = false

    internal var lastHandle: StubFraudHandle? = null

    internal var prepareCount = 0

    internal var lastLocation: Location? = null

    internal val warmUpProjectNumbers = mutableListOf<Long?>()

    internal var onWarmUp: (() -> Unit)? = null

    class StubFraudHandle(private val payload: String) {
        val sealOptions = mutableListOf<Map<String, Any?>>()

        fun seal(options: Map<String, Any?>): Map<String, Any?> {
            sealOptions.add(options.toMap())
            return mapOf("payload" to payload)
        }
    }

    override fun prepareFraudPayload(
        context: Context,
        logger: RadarLogger,
        location: Location?,
        googlePlayProjectNumber: Long?,
        callback: (Radar.RadarStatus, RadarPreparedFraudPayload?) -> Unit
    ) {
        prepareCount++
        lastLocation = location
        val handle = StubFraudHandle(mockPayload)
        lastHandle = handle
        callback(mockStatus, if (mockPayloadMissing) null else RadarPreparedFraudPayload(handle))
    }

    override fun warmUpIntegrity(context: Context, googlePlayProjectNumber: Long?) {
        warmUpProjectNumbers.add(googlePlayProjectNumber)
        onWarmUp?.invoke()
    }
}
