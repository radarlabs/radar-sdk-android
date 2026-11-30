package io.radar.sdk.helpers

import android.content.Context
import io.radar.sdk.RadarPermissionsHelper

internal class RadarPermissionsHelperMock : RadarPermissionsHelper() {

    internal var mockFineLocationPermissionGranted: Boolean = false

    internal var mockCoarseLocationPermissionGranted: Boolean = false

    internal var mockLocationServicesEnabled: Boolean = true

    // When `null`, checks the real permissions.
    internal var mockBluetoothPermissionsGranted: Boolean? = null

    override fun fineLocationPermissionGranted(context: Context): Boolean = mockFineLocationPermissionGranted

    override fun coarseLocationPermissionGranted(context: Context): Boolean = mockCoarseLocationPermissionGranted

    override fun locationServicesEnabled(context: Context): Boolean = mockLocationServicesEnabled

    override fun bluetoothPermissionsGranted(context: Context): Boolean = mockBluetoothPermissionsGranted ?: super.bluetoothPermissionsGranted(context)
}
