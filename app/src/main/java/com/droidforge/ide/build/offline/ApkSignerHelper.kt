package com.droidforge.ide.build.offline

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.droidforge.ide.data.LoadedSigningKey
import java.io.File

object ApkSignerHelper {

    fun signApk(
        unsignedApk: File,
        signedApk: File,
        signingKey: LoadedSigningKey,
        minSdkVersion: Int = 24
    ) {
        signedApk.parentFile?.mkdirs()
        if (signedApk.exists()) signedApk.delete()

        val signerConfig = ApkSigner.SignerConfig.Builder(
            signingKey.config.alias,
            signingKey.privateKey,
            signingKey.certChain
        ).build()

        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsignedApk)
            .setOutputApk(signedApk)
            .setMinSdkVersion(minSdkVersion.coerceAtLeast(21))
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setCreatedBy("DroidForge IDE 1.0")
            .build()
            .sign()
    }

    fun verifyApk(apkFile: File): String {
        val result = ApkVerifier.Builder(apkFile).build().verify()
        return buildString {
            appendLine(if (result.isVerified) "Chữ ký APK hợp lệ ✓" else "Chữ ký APK KHÔNG hợp lệ ✗")
            appendLine("• v1 (JAR): ${if (result.isVerifiedUsingV1Scheme) "Có" else "Không"}")
            appendLine("• v2 (APK Signature Scheme v2): ${if (result.isVerifiedUsingV2Scheme) "Có" else "Không"}")
            appendLine("• v3 (APK Signature Scheme v3): ${if (result.isVerifiedUsingV3Scheme) "Có" else "Không"}")
            result.signerCertificates.firstOrNull()?.let { cert ->
                appendLine("• Subject: ${cert.subjectX500Principal.name}")
                appendLine("• Hết hạn: ${cert.notAfter}")
            }
            if (result.errors.isNotEmpty()) {
                appendLine("• Lỗi: ${result.errors.joinToString("; ")}")
            }
        }
    }
}
