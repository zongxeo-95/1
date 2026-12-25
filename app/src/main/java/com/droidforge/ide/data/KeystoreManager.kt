package com.droidforge.ide.data

import com.droidforge.ide.DroidForgeApp
import com.droidforge.ide.model.KeystoreConfig
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.UUID

data class LoadedSigningKey(
    val config: KeystoreConfig,
    val privateKey: PrivateKey,
    val certChain: List<X509Certificate>,
    val sha1: String,
    val sha256: String,
    val subjectDn: String,
    val validUntil: Date
)

class KeystoreManager(private val prefs: PreferencesManager) {

    private val dir: File get() = DroidForgeApp.instance.keystoresDir

    fun getAllKeystores(): List<KeystoreConfig> {
        val debug = ensureDebugKeystore()
        val customs = prefs.loadKeystores().filter { File(it.path).exists() }
        return listOf(debug) + customs
    }

    fun getActiveKeystore(): KeystoreConfig {
        val all = getAllKeystores()
        return all.firstOrNull { it.id == prefs.activeKeystoreId } ?: all.first()
    }

    fun ensureDebugKeystore(): KeystoreConfig {
        val file = File(dir, "debug.p12")
        val config = KeystoreConfig(
            id = "debug_builtin",
            displayName = "Android Debug Keystore (Mặc định)",
            path = file.absolutePath,
            alias = "androiddebugkey",
            storePassword = "android",
            keyPassword = "android",
            isDebug = true
        )
        if (!file.exists()) {
            generatePkcs12Keystore(
                targetFile = file,
                alias = config.alias,
                storePassword = config.storePassword,
                keyPassword = config.keyPassword,
                commonName = "Android Debug",
                organization = "DroidForge IDE",
                orgUnit = "Debug",
                locality = "Ho Chi Minh",
                state = "VN",
                country = "VN",
                validityYears = 30
            )
        }
        return config
    }

    fun createReleaseKeystore(
        displayName: String,
        alias: String,
        storePassword: String,
        keyPassword: String,
        commonName: String,
        organization: String,
        orgUnit: String,
        locality: String,
        state: String,
        country: String,
        validityYears: Int = 25
    ): KeystoreConfig {
        val id = UUID.randomUUID().toString().take(8)
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "release" }
        val file = File(dir, "${safeName}_$id.p12")
        generatePkcs12Keystore(
            targetFile = file,
            alias = alias,
            storePassword = storePassword,
            keyPassword = keyPassword,
            commonName = commonName.ifBlank { "DroidForge App" },
            organization = organization.ifBlank { "DroidForge" },
            orgUnit = orgUnit.ifBlank { "Mobile" },
            locality = locality.ifBlank { "Ho Chi Minh" },
            state = state.ifBlank { "VN" },
            country = country.take(2).ifBlank { "VN" }.uppercase(),
            validityYears = validityYears.coerceIn(1, 50)
        )
        val cfg = KeystoreConfig(
            id = id,
            displayName = displayName.ifBlank { safeName },
            path = file.absolutePath,
            alias = alias,
            storePassword = storePassword,
            keyPassword = keyPassword,
            isDebug = false
        )
        val updated = prefs.loadKeystores() + cfg
        prefs.saveKeystores(updated)
        prefs.activeKeystoreId = cfg.id
        return cfg
    }

    fun registerImportedKeystore(
        displayName: String,
        copiedFile: File,
        alias: String,
        storePassword: String,
        keyPassword: String
    ): KeystoreConfig {
        // Validate by loading it first
        val test = KeystoreConfig(
            id = UUID.randomUUID().toString().take(8),
            displayName = displayName,
            path = copiedFile.absolutePath,
            alias = alias,
            storePassword = storePassword,
            keyPassword = keyPassword,
            isDebug = false
        )
        loadSigningKey(test) // Throws if wrong password/alias/corrupt
        val updated = prefs.loadKeystores() + test
        prefs.saveKeystores(updated)
        prefs.activeKeystoreId = test.id
        return test
    }

    fun deleteKeystore(id: String) {
        if (id == "debug_builtin") return
        val list = prefs.loadKeystores()
        val target = list.firstOrNull { it.id == id }
        if (target != null) {
            File(target.path).delete()
            prefs.saveKeystores(list.filterNot { it.id == id })
            if (prefs.activeKeystoreId == id) {
                prefs.activeKeystoreId = "debug_builtin"
            }
        }
    }

    fun loadSigningKey(config: KeystoreConfig): LoadedSigningKey {
        val file = File(config.path)
        require(file.exists()) { "Không tìm thấy tệp keystore: ${file.name}" }

        val typesToTry = listOf("PKCS12", "JKS", "BKS")
        var lastError: Exception? = null
        for (type in typesToTry) {
            try {
                val ks = KeyStore.getInstance(type)
                FileInputStream(file).use { ks.load(it, config.storePassword.toCharArray()) }
                val effectiveAlias = if (ks.containsAlias(config.alias)) {
                    config.alias
                } else {
                    ks.aliases().toList().firstOrNull()
                        ?: error("Keystore không chứa alias nào")
                }
                val key = ks.getKey(effectiveAlias, config.keyPassword.toCharArray()) as? PrivateKey
                    ?: error("Không thể đọc PrivateKey cho alias '$effectiveAlias'")
                val chain = ks.getCertificateChain(effectiveAlias)
                    ?.mapNotNull { it as? X509Certificate }
                    ?: listOfNotNull(ks.getCertificate(effectiveAlias) as? X509Certificate)
                require(chain.isNotEmpty()) { "Không tìm thấy chứng chỉ X.509" }
                val cert = chain.first()
                return LoadedSigningKey(
                    config = config.copy(alias = effectiveAlias),
                    privateKey = key,
                    certChain = chain,
                    sha1 = digestHex(cert.encoded, "SHA-1"),
                    sha256 = digestHex(cert.encoded, "SHA-256"),
                    subjectDn = cert.subjectX500Principal.name,
                    validUntil = cert.notAfter
                )
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("Không mở được keystore: ${lastError?.message}", lastError)
    }

    private fun generatePkcs12Keystore(
        targetFile: File,
        alias: String,
        storePassword: String,
        keyPassword: String,
        commonName: String,
        organization: String,
        orgUnit: String,
        locality: String,
        state: String,
        country: String,
        validityYears: Int
    ) {
        targetFile.parentFile?.mkdirs()

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + validityYears.toLong() * 365L * 86_400_000L)
        val serial = BigInteger(128, SecureRandom()).abs()

        val dn = "CN=${escapeDn(commonName)}, OU=${escapeDn(orgUnit)}, O=${escapeDn(organization)}, L=${escapeDn(locality)}, ST=${escapeDn(state)}, C=${escapeDn(country)}"
        val x500Name = X500Name(dn)

        val certBuilder = JcaX509v3CertificateBuilder(
            x500Name,
            serial,
            notBefore,
            notAfter,
            x500Name,
            keyPair.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA")
            .setProvider(BouncyCastleProvider.PROVIDER_NAME)
            .build(keyPair.private)

        val certHolder = certBuilder.build(signer)
        val certificate = JcaX509CertificateConverter()
            .setProvider(BouncyCastleProvider.PROVIDER_NAME)
            .getCertificate(certHolder)

        val ks = KeyStore.getInstance("PKCS12", BouncyCastleProvider.PROVIDER_NAME)
        ks.load(null, null)
        ks.setKeyEntry(alias, keyPair.private, keyPassword.toCharArray(), arrayOf(certificate))

        FileOutputStream(targetFile).use { out ->
            ks.store(out, storePassword.toCharArray())
        }
    }

    private fun escapeDn(value: String): String =
        value.replace(",", "\\,").replace("=", "\\=").replace("\"", "").trim()

    private fun digestHex(bytes: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }
}
