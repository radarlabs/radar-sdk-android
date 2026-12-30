package io.radar.sdk

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.radar.sdk.model.RadarConfig
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.max

internal class RadarActivityLifecycleCallbacks(
    private val fraud: Boolean = false
) : Application.ActivityLifecycleCallbacks {
    private var count = 0
    private var isFirstOnResume = true
    private val wrappedActivities = mutableSetOf<Activity>()

    companion object {
        var foreground: Boolean = false
            private set

        private const val TAG = "RadarActivityLifecycle"
        private const val CAMPAIGN_LOGGED = "radar_campaign_logged"

        // Static because each Radar.initialize() call creates a new instance.
        private val startedActivities: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())
        private var appOpenPending = true
    }

    private fun updatePermissionsDenied(activity: Activity) {
        try {
            if (ContextCompat.checkSelfPermission(activity.applicationContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_DENIED &&
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_FINE_LOCATION)) {
                RadarSettings.setPermissionsDenied(activity.applicationContext, true)
            }
            if (ContextCompat.checkSelfPermission(activity.applicationContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_DENIED &&
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                RadarSettings.setPermissionsDenied(activity.applicationContext, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, e.message, e)
        }
    }

    internal fun wrapActivity(activity: Activity) {
        val window = activity.window
        val originalCallback = window.callback

        window.callback = object : Window.Callback by originalCallback {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                try {
                    val inputDevice = InputDevice.getDevice(event.deviceId)

                    if (
                        event.getToolType(0) == MotionEvent.TOOL_TYPE_UNKNOWN ||
                        inputDevice?.isVirtual == true
                    ) {
                        RadarSettings.setSharing(activity.applicationContext, true)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, e.message, e)
                }

                return originalCallback.dispatchTouchEvent(event)
            }
        }

        wrappedActivities.add(activity)
    }

    private fun logAppOpen(intent: Intent?) {
        val wasPending = appOpenPending
        appOpenPending = false

        if (intent != null && claimCampaign(intent)) {
            Radar.logOpenedAppConversion(intent)
        } else if (wasPending) {
            Radar.logOpenedAppConversion(Intent())
        }
    }

    /**
     * Returns whether the intent has a campaign that hasn't been logged, and marks it as logged.
     */
    private fun claimCampaign(intent: Intent): Boolean = try {
        val unlogged = !intent.getStringExtra(RadarNotificationHelper.RADAR_CAMPAIGN_ID).isNullOrEmpty() &&
            !intent.getBooleanExtra(CAMPAIGN_LOGGED, false) &&
            // Reopening from Recents can deliver an old notification intent again.
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
        if (unlogged) {
            intent.putExtra(CAMPAIGN_LOGGED, true)
        }
        unlogged
    } catch (e: Exception) {
        // Extras throw if the intent holds a parcelable that can't be read.
        Log.e(TAG, e.message, e)
        false
    }

    override fun onActivityResumed(activity: Activity) {
        startedActivities.add(activity)
        // Only an Activity can tell us if Android suggests a rationale after a denial.
        RadarUtils.getBluetoothAuthorization(activity)
        val wasBackgrounded = count == 0
        if (count == 0 && !isFirstOnResume) {
            try {
                val updated = RadarSettings.updateSessionId(activity.applicationContext)
                if (updated) {
                    val usage = "resume"
                    Radar.apiClient.getConfig(
                        usage = usage,
                        callback = object : RadarApiClient.RadarGetConfigApiCallback {
                            override fun onComplete(status: Radar.RadarStatus, config: RadarConfig?) {
                                if (config == null) {
                                    return
                                }

                                if (status == Radar.RadarStatus.SUCCESS) {
                                    Radar.locationManager.updateTrackingFromMeta(config.meta)
                                    RadarSettings.setSdkConfiguration(activity.applicationContext, config.meta.sdkConfiguration)

                                    val updatedConfig = RadarSettings.getSdkConfiguration(activity.applicationContext)
                                    if (updatedConfig.useSyncRegion) {
                                        Radar.syncManager.start(86400 * 1000L)
                                    } else {
                                        Radar.syncManager.stop()
                                    }
                                }

                                val sdkConfiguration = RadarSettings.getSdkConfiguration(activity.applicationContext)
                                if (sdkConfiguration.trackOnceOnAppOpen || sdkConfiguration.startTrackingOnInitialize) {
                                    Radar.trackOnce()
                                    if (sdkConfiguration.startTrackingOnInitialize && !RadarSettings.getTracking(activity.applicationContext)) {
                                        Radar.startTracking(Radar.getTrackingOptions())
                                    }
                                }
                            }
                        }
                    )
                } else {
                    val sdkConfiguration = RadarSettings.getSdkConfiguration(activity.applicationContext)
                    if (sdkConfiguration.trackOnceOnAppOpen || sdkConfiguration.startTrackingOnInitialize) {
                        Radar.trackOnce()
                        if (sdkConfiguration.startTrackingOnInitialize && !RadarSettings.getTracking(activity.applicationContext)) {
                            Radar.startTracking(Radar.getTrackingOptions())
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, e.message, e)
            }
        }
        count++
        isFirstOnResume = false
        foreground = count > 0
        if (wasBackgrounded) {
            Radar.handleForegroundProcessStart()
            Radar.handleBeaconRangingForeground()
        }
        logAppOpen(activity.intent)

        updatePermissionsDenied(activity)

        if (fraud && !wrappedActivities.contains(activity)) {
            wrapActivity(activity)
        }
    }

    override fun onActivityPaused(activity: Activity) {
        // The SDK can be initialized after this activity's onStart.
        startedActivities.add(activity)
        count = max(count - 1, 0)
        foreground = count > 0
        if (!foreground) {
            Radar.handleBeaconRangingBackground()
        }

        updatePermissionsDenied(activity)
        Radar.logResigningActive()
        Radar.dismissInAppMessage()
    }

    override fun onActivityStarted(activity: Activity) {
        startedActivities.add(activity)
        updatePermissionsDenied(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities.remove(activity)
        if (startedActivities.isEmpty() && !activity.isChangingConfigurations) {
            appOpenPending = true
        }
        updatePermissionsDenied(activity)
        Radar.logBackgrounding()
    }

    override fun onActivityDestroyed(activity: Activity) {
        startedActivities.remove(activity)
        wrappedActivities.remove(activity)
        updatePermissionsDenied(activity)
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
        try {
            if (activity.intent?.getBooleanExtra(CAMPAIGN_LOGGED, false) == true) {
                outState.putBoolean(CAMPAIGN_LOGGED, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, e.message, e)
        }
        updatePermissionsDenied(activity)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        try {
            // If Android killed the process, it restores the original intent, without the mark.
            if (savedInstanceState?.getBoolean(CAMPAIGN_LOGGED) == true) {
                activity.intent?.putExtra(CAMPAIGN_LOGGED, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, e.message, e)
        }
        updatePermissionsDenied(activity)
    }
}
