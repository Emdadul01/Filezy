package com.filezy.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Signs with a key made on this phone (kept in Android Keystore, lost if Filezy is uninstalled). */
object ApkSign {
    private const val ALIAS = "filezy_apk_sign"

    fun sign(apk: File): File {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build()
            KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        }
        val signer = ApkSigner.SignerConfig.Builder(
            "filezy", ks.getKey(ALIAS, null) as PrivateKey, listOf(ks.getCertificate(ALIAS) as X509Certificate)
        ).build()
        val out = File(apk.parentFile, apk.nameWithoutExtension + "-signed.apk")
        ApkSigner.Builder(listOf(signer)).setInputApk(apk).setOutputApk(out).build().sign()
        return out
    }
}
