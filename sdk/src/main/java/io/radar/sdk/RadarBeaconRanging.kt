package io.radar.sdk

import android.os.Build
import androidx.annotation.RequiresApi
import io.radar.sdk.Radar.RadarStatus
import io.radar.sdk.model.RadarBeacon

/**
 * Ranges the beacons that a nearby beacon search found, then calls [then] with the ranged beacons, or with null when
 * ranging fails. When the search found nothing to range, it calls [then] with an empty array.
 *
 * With [startMonitoring], it also starts background monitoring of the beacons it ranges.
 */
@RequiresApi(Build.VERSION_CODES.O)
internal fun rangeSearchedBeacons(
    uuids: Array<String>?,
    uids: Array<String>?,
    beacons: Array<RadarBeacon>?,
    background: Boolean,
    startMonitoring: Boolean,
    trace: RadarTraceSpan,
    then: (Array<RadarBeacon>?) -> Unit
) {
    val rangingCallback = object : Radar.RadarBeaconCallback {
        override fun onComplete(status: RadarStatus, beacons: Array<RadarBeacon>?) {
            then(beacons.takeIf { status == RadarStatus.SUCCESS })
        }
    }

    if (!uuids.isNullOrEmpty() || !uids.isNullOrEmpty()) {
        if (startMonitoring) {
            Radar.beaconMonitoringManager.startMonitoringBeaconUUIDs(uuids, uids)
        }
        Radar.oneShotBeaconManager.rangeBeaconUUIDs(uuids, uids, background, rangingCallback.traced(trace, "uuids"))
    } else if (beacons != null) {
        if (startMonitoring) {
            Radar.beaconMonitoringManager.startMonitoringBeacons(beacons)
        }
        Radar.oneShotBeaconManager.rangeBeacons(beacons, background, rangingCallback.traced(trace, "beacons"))
    } else {
        then(arrayOf())
    }
}
