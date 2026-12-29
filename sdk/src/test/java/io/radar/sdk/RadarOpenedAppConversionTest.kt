package io.radar.sdk

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.radar.sdk.helpers.RadarApiHelperMock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RadarOpenedAppConversionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val apiHelperMock = RadarApiHelperMock()
    private val foregroundField = callbacksField("foreground")
    private val originalForeground = foregroundField.getBoolean(null)

    /** An intent whose extras can't be read, like one that holds a parcelable of an unknown class. */
    private class UnreadableIntent : Intent() {
        override fun getStringExtra(name: String?): String? = throw RuntimeException("Unreadable extras")

        override fun getBooleanExtra(name: String?, defaultValue: Boolean): Boolean = throw RuntimeException("Unreadable extras")
    }

    @Before
    fun setUp() {
        resetAppOpenState()
        Radar.logger = RadarLogger(context)
        Radar.apiClient = RadarApiClient(context, Radar.logger).apply { apiHelper = apiHelperMock }
        Radar.initialize(context, PUBLISHABLE_KEY)
        RadarSettings.setSdkConfiguration(context, null)
        passCooldown()
        apiHelperMock.clearCapturedParams()
    }

    @After
    fun tearDown() {
        resetAppOpenState()
        foregroundField.setBoolean(null, originalForeground)
    }

    @Test
    fun coldOpenLogsOnce() {
        open()

        assertOpens(null)
    }

    @Test
    fun navigatingToAnotherActivityAndBackLogsNothingMore() {
        val a = open()
        val b = navigate(from = a)
        navigateBack(from = b, to = a)

        assertOpens(null)
    }

    @Test
    fun pausingWithoutStoppingLogsNothing() {
        val a = open()
        // A permission dialog covers the activity, so it pauses but doesn't stop.
        a.pause()
        passCooldown()
        a.resume()

        assertOpens(null)
    }

    @Test
    fun returningFromBackgroundLogsOnce() {
        val a = open()
        background(a)
        reopen(a)
        navigate(from = a)

        assertOpens(null, null)
    }

    @Test
    fun rotatingLogsNothing() {
        val a = open()
        passCooldown()
        // Stops, destroys and recreates the activity, like a rotation.
        a.recreate()

        assertOpens(null)
    }

    @Test
    fun initializingAfterTheActivityResumedLogsOnce() {
        // Without callbacks, the SDK sees neither onStart nor onResume.
        val a = withoutLifecycleCallbacks { open() }
        assertOpens()

        val b = navigate(from = a)
        navigateBack(from = b, to = a)
        assertOpens(null)

        background(a)
        reopen(a)
        assertOpens(null, null)
    }

    @Test
    fun initializingAgainMidUseLogsNothing() {
        val a = open()
        passCooldown()
        Radar.initialize(context, PUBLISHABLE_KEY)
        navigate(from = a)

        assertOpens(null)
    }

    @Test
    fun initializingAgainWithExpiredSessionLogsNothing() {
        open()
        passCooldown()
        expireSession()
        Radar.initialize(context, PUBLISHABLE_KEY)

        assertOpens(null)
    }

    @Test
    fun notificationTapWhileOpenLogsCampaignOnce() {
        val a = open()
        val b = navigate(from = a, intent = campaignIntent("campaign-1"))
        assertOpens(null, "campaign-1")

        b.pause()
        passCooldown()
        b.resume()
        assertOpens(null, "campaign-1")
    }

    @Test
    fun secondTapOfTheSameCampaignLogsAgain() {
        val a = open(campaignIntent("campaign-1"))
        navigate(from = a, intent = campaignIntent("campaign-1"))

        assertOpens("campaign-1", "campaign-1")
    }

    @Test
    fun notificationTapAfterSessionExpiresKeepsCampaign() {
        val a = open()
        background(a)
        passCooldown()
        expireSession()
        val sessionId = RadarSettings.getSessionId(context)
        open(campaignIntent("campaign-1"))

        assertNotEquals(sessionId, RadarSettings.getSessionId(context))
        assertOpens(null, "campaign-1")
    }

    @Test
    fun reopeningAfterCampaignWasLoggedHasNoCampaign() {
        val a = open(campaignIntent("campaign-1"))
        background(a)
        reopen(a)

        assertOpens("campaign-1", null)
    }

    @Test
    fun reopeningAfterProcessDeathHasNoCampaign() {
        val a = open(campaignIntent("campaign-1"))
        val state = Bundle()
        a.pause().stop().saveInstanceState(state).destroy()

        // A new process starts with fresh state, and Android passes the original intent.
        resetAppOpenState()
        passCooldown()
        Robolectric.buildActivity(Activity::class.java, campaignIntent("campaign-1")).create(state).start().resume()

        assertOpens("campaign-1", null)
    }

    @Test
    fun reopeningFromRecentsHasNoCampaign() {
        open(campaignIntent("campaign-1").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))

        assertOpens(null)
    }

    @Test
    fun unreadableExtrasStillLogOpen() {
        open(UnreadableIntent())

        assertOpens(null)
    }

    private fun campaignIntent(campaignId: String) = Intent().putExtra(RadarNotificationHelper.RADAR_CAMPAIGN_ID, campaignId)

    private fun open(intent: Intent? = null): ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java, intent).create().start().resume()

    /** Android pauses the old activity, then starts and resumes the new one, then stops the old one. */
    private fun navigate(from: ActivityController<Activity>, intent: Intent? = null): ActivityController<Activity> {
        from.pause()
        passCooldown()
        val to = open(intent)
        from.stop()
        return to
    }

    private fun navigateBack(from: ActivityController<Activity>, to: ActivityController<Activity>) {
        from.pause()
        passCooldown()
        to.restart().resume()
        from.stop().destroy()
    }

    private fun background(activity: ActivityController<Activity>) {
        activity.pause().stop()
    }

    private fun reopen(activity: ActivityController<Activity>) {
        passCooldown()
        activity.restart().resume()
    }

    /** Asserts the campaign ID of every opened_app event so far, or null for an event without one. */
    private fun assertOpens(vararg campaignIds: String?) {
        val opens = apiHelperMock.capturedEvents.filter { it.getString("type") == "opened_app" }
        assertEquals(campaignIds.toList(), opens.map { it.optJSONObject("metadata")?.opt("campaignId") })
    }

    /** Makes the last logged event older than the 1 second cooldown, so the cooldown can't hide a repeated event. */
    private fun passCooldown() {
        preferences().edit().remove("last_app_open_time").commit()
    }

    private fun expireSession() {
        preferences().edit().putLong("session_id", System.currentTimeMillis() / 1000 - 301).commit()
    }

    private fun preferences() = context.getSharedPreferences("RadarSDK", Context.MODE_PRIVATE)

    private fun <T> withoutLifecycleCallbacks(block: () -> T): T {
        val application = context as Application
        val field = Radar::class.java.getDeclaredField("activityLifecycleCallbacks").apply { isAccessible = true }
        val callbacks = field.get(Radar) as RadarActivityLifecycleCallbacks
        application.unregisterActivityLifecycleCallbacks(callbacks)
        return try {
            block()
        } finally {
            application.registerActivityLifecycleCallbacks(callbacks)
        }
    }

    /** Clears the state that outlives a RadarActivityLifecycleCallbacks instance. */
    private fun resetAppOpenState() {
        callbacksField("appOpenPending").setBoolean(null, true)
        (callbacksField("startedActivities").get(null) as MutableSet<*>).clear()
    }

    private fun callbacksField(name: String) = RadarActivityLifecycleCallbacks::class.java.getDeclaredField(name).apply { isAccessible = true }

    private companion object {
        const val PUBLISHABLE_KEY = "prj_test_pk_0000000000000000000000000000000000000000"
    }
}
