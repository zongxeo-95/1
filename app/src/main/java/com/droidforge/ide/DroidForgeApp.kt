package com.droidforge.ide

import android.app.Application
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.Security

class DroidForgeApp : Application() {

    lateinit var projectsDir: File
        private set
    lateinit var keystoresDir: File
        private set
    lateinit var toolchainDir: File
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        projectsDir = File(filesDir, "projects").apply { mkdirs() }
        keystoresDir = File(filesDir, "keystores").apply { mkdirs() }
        toolchainDir = File(filesDir, "toolchain").apply { mkdirs() }

        // Ensure full BouncyCastle provider is registered for PKCS12 / X.509 cert generation
        val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        if (existing == null || existing.javaClass.name != BouncyCastleProvider::class.java.name) {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.addProvider(BouncyCastleProvider())
        }
    }

    companion object {
        lateinit var instance: DroidForgeApp
            private set
    }
}
