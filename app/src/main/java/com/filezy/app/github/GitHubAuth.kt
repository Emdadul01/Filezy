package com.filezy.app.github

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * "Sign in with GitHub" without a password or a web redirect (OAuth device flow): the app shows a short code,
 * the user types it on github.com/login/device and approves, the app receives a token.
 * It needs the Client ID of an OAuth App with "Enable Device Flow" ticked (see the sign-in dialog).
 */
object GitHubAuth {

    /** Optional: put your OAuth App Client ID here to skip asking for it in the app. */
    const val DEFAULT_CLIENT_ID = "Ov23ctvdPHFuJj2i8dux"

    class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val expiresIn: Int,
        val interval: Int
    )

    private fun post(base: String, path: String, form: Map<String, String>): Map<String, Any?> {
        val body = form.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20000
            c.readTimeout = 30000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.setRequestProperty("User-Agent", "Filezy-Android")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val stream = if (code in 200..399) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val json = try {
                MiniJson.parse(text).jMap()
            } catch (e: IllegalArgumentException) {
                emptyMap()
            }
            if (json.isEmpty()) throw GhException("GitHub answered $code with an unreadable reply", code)
            return json
        } catch (e: IOException) {
            throw GhException("Network error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            c.disconnect()
        }
    }

    private fun explain(json: Map<String, Any?>): String {
        val err = json.jStr("error")
        val desc = json.jStr("error_description")
        return when (err) {
            "device_flow_disabled" -> "Device Flow is switched off for this OAuth App. Open the app's page on GitHub and tick \"Enable Device Flow\"."
            "Not Found", "incorrect_client_credentials" -> "GitHub does not know this Client ID. Check it."
            else -> if (desc.isNotEmpty()) desc else err
        }
    }

    fun requestCode(clientId: String, scope: String = "repo", base: String = "https://github.com"): DeviceCode {
        val j = post(base, "/login/device/code", mapOf("client_id" to clientId, "scope" to scope))
        if (j.jStr("device_code").isEmpty()) throw GhException(explain(j))
        return DeviceCode(
            j.jStr("device_code"),
            j.jStr("user_code"),
            j.jStr("verification_uri").ifEmpty { "https://github.com/login/device" },
            j.jLong("expires_in").toInt().let { if (it <= 0) 900 else it },
            j.jLong("interval").toInt().let { if (it <= 0) 5 else it }
        )
    }

    /** Waits until the user approves (or the code expires / is refused) and returns the access token. */
    fun waitForToken(
        clientId: String,
        code: DeviceCode,
        isCancelled: () -> Boolean,
        base: String = "https://github.com",
        sleepMs: (Long) -> Unit = { Thread.sleep(it) }
    ): String {
        var interval = code.interval
        val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
        while (true) {
            // sleep in small steps so Cancel reacts quickly
            var left = interval * 1000L
            while (left > 0) {
                if (isCancelled()) throw GhCancelled()
                val step = minOf(left, 250L)
                sleepMs(step)
                left -= step
            }
            if (isCancelled()) throw GhCancelled()
            if (System.currentTimeMillis() > deadline) throw GhException("The code expired. Start the sign-in again.")
            val j = post(
                base, "/login/oauth/access_token",
                mapOf(
                    "client_id" to clientId,
                    "device_code" to code.deviceCode,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
                )
            )
            val token = j.jStr("access_token")
            if (token.isNotEmpty()) return token
            when (j.jStr("error")) {
                "authorization_pending" -> {}
                "slow_down" -> interval = j.jLong("interval").toInt().let { if (it > interval) it else interval + 5 }
                "expired_token" -> throw GhException("The code expired. Start the sign-in again.")
                "access_denied" -> throw GhException("Sign-in was refused on GitHub.")
                else -> throw GhException(explain(j))
            }
        }
    }
}
