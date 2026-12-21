package io.radar.sdk

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.text.ParseException
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.util.*
import kotlin.math.abs

internal enum class ConnectionType(val value: String) {
    CELLULAR("cellular"),
    UNKNOWN("unknown"),
    WIFI("wifi")
}

internal object RadarUtils {

    private fun getSharedPreferences(context: Context): SharedPreferences = context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE)

    internal val deviceModel = Build.MODEL

    internal val deviceOS = Build.VERSION.RELEASE

    internal val country: String
        get() = Locale.getDefault().country

    internal const val SDK_VERSION: String = BuildConfig.VERSION_NAME

    internal val timeZoneOffset: Int
        get() {
            val timeZone = Calendar.getInstance().timeZone
            var offset = timeZone.rawOffset
            if (timeZone.inDaylightTime(Date())) {
                offset += timeZone.dstSavings
            }
            return offset / 1000
        }

    @SuppressLint("HardwareIds")
    internal fun getDeviceId(context: Context): String? = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)

    internal const val DEVICE_TYPE = "Android"

    /** The cross-platform SDK type reported for apps that call the SDK directly instead of through a wrapper. */
    internal const val NATIVE_X_PLATFORM_SDK_TYPE = "Native"

    internal val deviceMake = Build.MANUFACTURER

    internal fun getLocationAuthorization(context: Context): String {
        var locationAuthorization = "NOT_DETERMINED"
        if (RadarSettings.getPermissionsDenied(context)) {
            locationAuthorization = "DENIED"
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            locationAuthorization = "GRANTED_FOREGROUND"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            locationAuthorization = "GRANTED_BACKGROUND"
        }
        return locationAuthorization
    }

    // true if the app can post notifications (POST_NOTIFICATIONS on Android 13+, app notification setting before) and,
    // on Android 8+, the user hasn't blocked every channel. The SDK's foreground service status channel doesn't count
    internal fun getNotificationAuthorization(context: Context): Boolean {
        val notificationManager = NotificationManagerCompat.from(context)
        if (!notificationManager.areNotificationsEnabled()) {
            return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return true
        }
        val channels = notificationManager.notificationChannels.filter { it.id != RadarForegroundService.CHANNEL_ID }
        return channels.isEmpty() || channels.any { it.importance != NotificationManager.IMPORTANCE_NONE }
    }

    internal fun getBluetoothAuthorization(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.applicationInfo.targetSdkVersion < Build.VERSION_CODES.S) {
            return null
        }

        return try {
            val permission = Manifest.permission.BLUETOOTH_SCAN
            val granted = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
            val observed = RadarSettings.hasObservedBluetoothPermission(context)
            if (!granted) {
                // Android can give the same result before the first prompt and after repeated denials.
                // Without a past decision or a hint to explain the next prompt, we cannot tell which.
                if (!observed && (context !is Activity || !ActivityCompat.shouldShowRequestPermissionRationale(context, permission))) {
                    return null
                }

                // An app update can remove the permission from the manifest. That is not a denial.
                val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                if (info.requestedPermissions?.contains(permission) != true) {
                    return null
                }
            }
            if (!observed) {
                RadarSettings.recordBluetoothPermission(context)
            }
            granted
        } catch (e: Exception) {
            null
        }
    }

    internal fun getLocationAccuracyAuthorization(context: Context): String {
        val olderThanAndroidS = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        val fineLocationGranted =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

        return if (olderThanAndroidS || fineLocationGranted) {
            "FULL"
        } else {
            "REDUCED"
        }
    }

    internal fun valid(location: Location): Boolean {
        val latitudeValid = !isWithinDegreeEpsilon(location.latitude, 0.0) && location.latitude > -90.0 && location.latitude < 90.0
        val longitudeValid = !isWithinDegreeEpsilon(location.longitude, 0.0) && location.longitude > -180.0 && location.longitude < 180.0
        val accuracyValid = location.accuracy > 0f
        return latitudeValid && longitudeValid && accuracyValid
    }

    private const val DEGREE_EPSILON = 0.00000001

    private fun isWithinDegreeEpsilon(firstValue: Double, secondValue: Double): Boolean = abs(firstValue - secondValue) < DEGREE_EPSILON

    // based on https://github.com/flutter/plugins/tree/master/packages/device_info/device_info
    internal fun isEmulator(): Boolean = (Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic")) ||
        Build.FINGERPRINT.startsWith("generic") ||
        Build.FINGERPRINT.startsWith("unknown") ||
        Build.HARDWARE.contains("goldfish") ||
        Build.HARDWARE.contains("ranchu") ||
        Build.MODEL.contains("google_sdk") ||
        Build.MODEL.contains("Emulator") ||
        Build.MODEL.contains("Android SDK built for x86") ||
        Build.MANUFACTURER.contains("Genymotion") ||
        Build.PRODUCT.contains("sdk_google") ||
        Build.PRODUCT.contains("google_sdk") ||
        Build.PRODUCT.contains("sdk") ||
        Build.PRODUCT.contains("sdk_x86") ||
        Build.PRODUCT.contains("vbox86p") ||
        Build.PRODUCT.contains("emulator") ||
        Build.PRODUCT.contains("simulator")

    internal fun isoStringToDate(str: String?): Date? {
        if (str == null) {
            return null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                return Date.from(ZonedDateTime.parse(str).toInstant())
            } catch (_: Exception) {
                // likely parsing error, maybe we don't need to try the fallbacks here, but just do it
            } catch (_: NoClassDefFoundError) {
                // class does not exist, try the fallbacks
            }
        }
        // fallback version
        val locale = Locale.US
        val patterns = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ", // +0530
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", // Z (literal)
            "yyyy-MM-dd'T'HH:mm:ssZ", // no millis, +0530
            "yyyy-MM-dd'T'HH:mm:ss'Z'" // no millis, Z
        )

        // Normalize "+05:00" → "+0500" since SimpleDateFormat Z doesn't handle colon
        val normalized = str.replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")

        for (pattern in patterns) {
            try {
                val df = SimpleDateFormat(pattern, locale)
                df.timeZone = TimeZone.getTimeZone("UTC")
                return df.parse(normalized)
            } catch (_: ParseException) {}
        }
        return null
    }

    internal fun dateToISOString(date: Date?): String? {
        if (date == null) {
            return null
        }

        val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        dateFormat.timeZone = TimeZone.getTimeZone("UTC")
        return dateFormat.format(date)
    }

    internal fun getConnectionType(context: Context): ConnectionType {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager?
        var result: ConnectionType = ConnectionType.UNKNOWN

        connectivityManager?.run {
            connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)?.run {
                if (hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    result = ConnectionType.WIFI
                } else if (hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    result = ConnectionType.CELLULAR
                } else {
                    result = ConnectionType.UNKNOWN
                }
            }
        }
        return result
    }

    internal fun getApplicationInfo(context: Context): Map<String, String> {
        val packageManager = context.packageManager
        val packageName = context.packageName

        return try {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val applicationInfo = packageManager.getApplicationInfo(packageName, 0)

            val appName = packageManager.getApplicationLabel(applicationInfo).toString()
            val appVersion = packageInfo.versionName ?: "Unknown"

            // `longVersionCode` is available from API 28+
            val buildNumber = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode.toString()
            } else {
                // API 27 and lower fall back to `versionCode`
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toString()
            }
            val bundleId = packageName

            mapOf(
                "name" to appName,
                "appVersion" to appVersion,
                "build" to buildNumber,
                "bundleId" to bundleId
            )
        } catch (e: Exception) {
            mapOf(
                "name" to "Unknown",
                "appVersion" to "Unknown",
                "build" to "Unknown",
                "bundleId" to context.packageName
            )
        }
    }
}
