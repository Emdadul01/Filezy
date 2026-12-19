package com.filezy.app.drive

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.filezy.app.github.MiniJson
import com.filezy.app.github.jMap
import com.filezy.app.github.jLong
import com.filezy.app.github.jStr
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Any problem talking to Google. [status] is the HTTP code (0 = network / local problem). */
class DriveException(message: String, val status: Int = 0, val reason: String = "") : Exception(message)

/** The user cancelled, or the system stopped the job. */
class DriveCancelled : Exception("Cancelled")

/** The saved Google sign-in does not work any more (revoked, expired, or never made). The user has to sign in again. */
class DriveSignInNeeded(message: String) : Exception(message)

/**
 * "Add a Google account": OAuth 2.0 authorization code flow with PKCE in the browser, no password in the app and no
 * Google library. Needs an OAuth client of type "Android" (package com.filezy.app + the SHA-1 of the signing key).
 * Only the narrow "drive.file" permission is requested: Filezy sees just the files it created itself.
 */
object GoogleAuth {

    /** Optional: put your OAuth client ID here to skip asking for it in the app. */
    const val DEFAULT_CLIENT_ID = "717277219444-aptdgs6g5cav6d621iapnn8k3jcquook.apps.googleusercontent.com"

    const val REDIRECT_URI = "com.filezy.app:/oauth2redirect"
    const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive.file"
    private const val SCOPE = "openid email $SCOPE_DRIVE"
    private const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"

    class Tokens(val access: String, val expiresAtMs: Long, val refresh: String, val scope: String, val email: String)

    private val random = SecureRandom()

    private fun b64url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun randomToken(bytes: Int = 32): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b64url(b)
    }

    fun challengeOf(verifier: String): String =
        b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun authUrl(clientId: String, state: String, challenge: String): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return AUTH_URL + "?client_id=" + e(clientId) +
            "&redirect_uri=" + e(REDIRECT_URI) +
            "&response_type=code" +
            "&scope=" + e(SCOPE) +
            "&code_challenge=" + e(challenge) +
            "&code_challenge_method=S256" +
            "&state=" + e(state) +
            "&access_type=offline" +
            "&prompt=" + e("select_account consent")
    }

    private fun post(form: Map<String, String>): Map<String, Any?> {
        val body = form.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }.toByteArray(Charsets.UTF_8)
        val c = URL(TOKEN_URL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20000
            c.readTimeout = 30000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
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
            if (json.isEmpty()) throw DriveException("Google answered $code with an unreadable reply", code)
            if (code !in 200..299 && json.jStr("error").isEmpty()) throw DriveException("Google answered $code", code)
            return json
        } catch (e: IOException) {
            throw DriveException("Network error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            c.disconnect()
        }
    }

    private fun explain(json: Map<String, Any?>): String {
        val err = json.jStr("error")
        val desc = json.jStr("error_description")
        return when {
            err == "invalid_client" -> "Google does not know this client ID. Check that it is an \"Android\" client and copy it again."
            err == "redirect_uri_mismatch" || desc.contains("redirect", true) ->
                "Google refused the redirect. In the Android client's Advanced settings turn on \"Enable custom URI scheme\"."
            desc.isNotEmpty() -> desc
            else -> err
        }
    }

    fun exchange(clientId: String, code: String, verifier: String): Tokens {
        val j = post(
            mapOf(
                "client_id" to clientId,
                "code" to code,
                "code_verifier" to verifier,
                "redirect_uri" to REDIRECT_URI,
                "grant_type" to "authorization_code"
            )
        )
        if (j.jStr("access_token").isEmpty()) throw DriveException(explain(j))
        val scope = j.jStr("scope")
        if (!scope.contains("drive.file")) {
            throw DriveException("Google Drive permission was not given. Sign in again and keep the Drive box ticked.")
        }
        val refresh = j.jStr("refresh_token")
        if (refresh.isEmpty()) throw DriveException("Google did not allow permanent access. Sign in again and accept everything it asks.")
        val expires = j.jLong("expires_in").let { if (it <= 0) 3600L else it }
        return Tokens(
            j.jStr("access_token"),
            System.currentTimeMillis() + (expires - 60) * 1000,
            refresh, scope, emailFromIdToken(j.jStr("id_token"))
        )
    }

    /** New short-lived access token. Returns (token, expiry in ms). */
    fun refresh(clientId: String, refreshToken: String): Pair<String, Long> {
        val j = post(
            mapOf(
                "client_id" to clientId,
                "refresh_token" to refreshToken,
                "grant_type" to "refresh_token"
            )
        )
        val tok = j.jStr("access_token")
        if (tok.isEmpty()) {
            val err = j.jStr("error")
            if (err == "invalid_grant" || err == "invalid_client" || err == "unauthorized_client") {
                throw DriveSignInNeeded(
                    "Google sign-in expired or was removed. Sign in again" +
                        " (if your Google Cloud app is still in \"Testing\", sign-ins end after 7 days: set it to \"In production\")."
                )
            }
            throw DriveException(explain(j))
        }
        val expires = j.jLong("expires_in").let { if (it <= 0) 3600L else it }
        return Pair(tok, System.currentTimeMillis() + (expires - 60) * 1000)
    }

    private fun emailFromIdToken(idToken: String): String {
        return try {
            val part = idToken.split('.').getOrNull(1) ?: return ""
            val json = String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)
            MiniJson.parse(json).jMap().jStr("email")
        } catch (e: Exception) {
            ""
        }
    }

    /** SHA-1 of the key this APK is signed with (the value Google asks for when the Android client is made). */
    @Suppress("DEPRECATION", "WrongConstant")
    fun signingSha1(ctx: Context): String {
        return try {
            val pm = ctx.packageManager
            val sigs = if (Build.VERSION.SDK_INT >= 28) {
                pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            } else {
                pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val first = sigs?.firstOrNull() ?: return ""
            MessageDigest.getInstance("SHA-1").digest(first.toByteArray())
                .joinToString(":") { String.format("%02X", it) }
        } catch (e: Exception) {
            ""
        }
    }
}

/**
 * The permanent Google sign-in (refresh token) kept on the phone, encrypted with an Android Keystore key
 * (it cannot be copied out, so a backup of the app data does not contain a usable sign-in).
 */
object DriveTokenStore {
    private const val FILE = "filezy_drive"
    private const val ALIAS = "filezy_drive_token_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun save(context: Context, refreshToken: String, email: String): Boolean {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val packed = cipher.iv + cipher.doFinal(refreshToken.toByteArray(Charsets.UTF_8))
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putString("refresh", Base64.encodeToString(packed, Base64.NO_WRAP))
                .putString("email", email)
                .putBoolean("signed", true)
                .commit()
            DriveApi.invalidateToken()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun refreshToken(context: Context): String? {
        return try {
            val sp = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            val packed = Base64.decode(sp.getString("refresh", null) ?: return null, Base64.NO_WRAP)
            if (packed.size <= 12) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed, 0, 12))
            String(cipher.doFinal(packed, 12, packed.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun email(context: Context): String =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("email", "") ?: ""

    /** Cheap check (no decryption): the screen asks this often. */
    fun signedIn(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("signed", false)

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
        DriveApi.invalidateToken()
    }
}
