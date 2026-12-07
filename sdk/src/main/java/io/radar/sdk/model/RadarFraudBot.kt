package io.radar.sdk.model

import org.json.JSONObject

/**
 * Represents the result of bot detection for location verification. Only present when bot detection ran.
 *
 * The values are strings so that values added by the server later are kept as-is.
 *
 * Note that these values should not be trusted unless you called `trackVerified()` instead of `trackOnce()`.
 *
 * @see [](https://radar.com/documentation/fraud)
 */
data class RadarFraudBot(
    /**
     * The result of bot detection. Current values are `good`, `bad`, `unknown`, and `not_detected`.
     */
    val result: String,

    /**
     * The type of bot detected, if any. Current values are `ai_agent`, `crawler`, `browser_automation`, `http_client`,
     * `botnet`, and `unknown`.
     */
    val type: String? = null,

    /**
     * The confidence of bot detection, if any. Current values are `low`, `medium`, and `high`.
     */
    val confidence: String? = null,

    /**
     * The name of the bot detected, if any.
     */
    val name: String? = null
) {
    companion object {
        private const val RESULT = "result"
        private const val TYPE = "type"
        private const val CONFIDENCE = "confidence"
        private const val NAME = "name"

        /**
         * Returns `null` if [json] is `null` or has no non-blank string `result`.
         */
        @JvmStatic
        fun fromJson(json: JSONObject?): RadarFraudBot? {
            val result = json?.stringOrNull(RESULT)
            if (json == null || result.isNullOrBlank()) {
                return null
            }
            return RadarFraudBot(
                result = result,
                type = json.stringOrNull(TYPE),
                confidence = json.stringOrNull(CONFIDENCE),
                name = json.stringOrNull(NAME)
            )
        }

        // optString coerces numbers and booleans to strings and returns "null" for JSON null, so read the raw value.
        private fun JSONObject.stringOrNull(key: String): String? = opt(key) as? String
    }

    fun toJson(): JSONObject = JSONObject().apply {
        putOpt(RESULT, result)
        putOpt(TYPE, type)
        putOpt(CONFIDENCE, confidence)
        putOpt(NAME, name)
    }
}
