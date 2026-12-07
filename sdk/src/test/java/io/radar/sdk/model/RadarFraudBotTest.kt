package io.radar.sdk.model

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RadarFraudBotTest {

    @Test
    fun testFromJsonFullBot() {
        val bot = RadarFraudBot.fromJson(
            JSONObject("""{"result":"good","type":"ai_agent","confidence":"high","name":"Example Agent"}""")
        )

        assertNotNull(bot)
        assertEquals("good", bot!!.result)
        assertEquals("ai_agent", bot.type)
        assertEquals("high", bot.confidence)
        assertEquals("Example Agent", bot.name)
    }

    @Test
    fun testFromJsonResultOnly() {
        val bot = RadarFraudBot.fromJson(JSONObject("""{"result":"not_detected"}"""))

        assertEquals(RadarFraudBot(result = "not_detected"), bot)
        assertNull(bot!!.type)
        assertNull(bot.confidence)
        assertNull(bot.name)
    }

    @Test
    fun testFromJsonNull() {
        assertNull(RadarFraudBot.fromJson(null))
    }

    @Test
    fun testFromJsonMissingOrInvalidResult() {
        assertNull(RadarFraudBot.fromJson(JSONObject("""{"type":"crawler","confidence":"low"}""")))
        assertNull(RadarFraudBot.fromJson(JSONObject("""{"result":null}""")))
        assertNull(RadarFraudBot.fromJson(JSONObject("""{"result":1}""")))
        assertNull(RadarFraudBot.fromJson(JSONObject("""{"result":""}""")))
        assertNull(RadarFraudBot.fromJson(JSONObject("""{"result":"  "}""")))
    }

    @Test
    fun testFromJsonKeepsUnknownValues() {
        val bot = RadarFraudBot.fromJson(
            JSONObject("""{"result":"suspicious","type":"new_kind","confidence":"very_high"}""")
        )

        assertEquals("suspicious", bot!!.result)
        assertEquals("new_kind", bot.type)
        assertEquals("very_high", bot.confidence)
    }

    @Test
    fun testFromJsonNonStringOptionalFields() {
        val bot = RadarFraudBot.fromJson(JSONObject("""{"result":"bad","type":2,"confidence":true,"name":null}"""))

        assertEquals(RadarFraudBot(result = "bad"), bot)
    }

    @Test
    fun testToJsonRoundTrip() {
        val bot = RadarFraudBot(result = "bad", type = "browser_automation", confidence = "medium", name = "Example")
        val json = bot.toJson()

        assertEquals("bad", json.getString("result"))
        assertEquals("browser_automation", json.getString("type"))
        assertEquals("medium", json.getString("confidence"))
        assertEquals("Example", json.getString("name"))
        assertEquals(bot, RadarFraudBot.fromJson(json))
    }

    @Test
    fun testToJsonOmitsNullFields() {
        val json = RadarFraudBot(result = "unknown").toJson()

        assertEquals(1, json.length())
        assertEquals("unknown", json.getString("result"))
        assertFalse(json.has("type"))
        assertFalse(json.has("confidence"))
        assertFalse(json.has("name"))
    }

    @Test
    fun testFraudFromJsonWithBot() {
        val fraud = RadarFraud.fromJson(
            JSONObject("""{"passed":true,"bot":{"result":"good","type":"ai_agent","confidence":"high","name":"Example Agent"}}""")
        )

        assertTrue(fraud.passed)
        assertEquals(
            RadarFraudBot(result = "good", type = "ai_agent", confidence = "high", name = "Example Agent"),
            fraud.bot
        )
    }

    @Test
    fun testFraudFromJsonWithoutBot() {
        assertNull(RadarFraud.fromJson(JSONObject("""{"passed":true}""")).bot)
        assertNull(RadarFraud.fromJson(JSONObject("""{"passed":true,"bot":null}""")).bot)
        assertNull(RadarFraud.fromJson(JSONObject("""{"passed":true,"bot":{"type":"crawler"}}""")).bot)
        assertNull(RadarFraud.fromJson(null).bot)
    }

    @Test
    fun testFraudToJsonRoundTrip() {
        val fraud = RadarFraud.fromJson(
            JSONObject("""{"passed":true,"jumped":true,"bot":{"result":"bad","type":"botnet"}}""")
        )
        val json = fraud.toJson()

        assertEquals("bad", json.getJSONObject("bot").getString("result"))
        assertEquals("botnet", json.getJSONObject("bot").getString("type"))
        assertEquals(fraud, RadarFraud.fromJson(json))
    }

    @Test
    fun testFraudToJsonOmitsMissingBot() {
        val fraud = RadarFraud.fromJson(JSONObject("""{"passed":true}"""))

        assertFalse(fraud.toJson().has("bot"))
    }
}
