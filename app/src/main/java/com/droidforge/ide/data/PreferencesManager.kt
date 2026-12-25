package com.droidforge.ide.data

import android.content.Context
import com.droidforge.ide.model.CloudConfig
import com.droidforge.ide.model.KeystoreConfig
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class PreferencesManager(context: Context) {

    private val prefs = context.getSharedPreferences("droidforge_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    var editorFontSize: Float
        get() = prefs.getFloat(KEY_FONT_SIZE, 14f)
        set(value) = prefs.edit().putFloat(KEY_FONT_SIZE, value.coerceIn(10f, 28f)).apply()

    var editorTabSize: Int
        get() = prefs.getInt(KEY_TAB_SIZE, 4)
        set(value) = prefs.edit().putInt(KEY_TAB_SIZE, value.coerceIn(2, 8)).apply()

    var editorWordWrap: Boolean
        get() = prefs.getBoolean(KEY_WORD_WRAP, false)
        set(value) = prefs.edit().putBoolean(KEY_WORD_WRAP, value).apply()

    var activeKeystoreId: String
        get() = prefs.getString(KEY_ACTIVE_KEYSTORE, "debug_builtin") ?: "debug_builtin"
        set(value) = prefs.edit().putString(KEY_ACTIVE_KEYSTORE, value).apply()

    var androidJarUrl: String
        get() = prefs.getString(
            KEY_ANDROID_JAR_URL,
            "https://github.com/Sable/android-platforms/raw/master/android-34/android.jar"
        ) ?: ""
        set(value) = prefs.edit().putString(KEY_ANDROID_JAR_URL, value.trim()).apply()

    var aapt2Url: String
        get() = prefs.getString(
            KEY_AAPT2_URL,
            "https://github.com/nicko88/aapt2/raw/main/arm64-v8a/aapt2"
        ) ?: ""
        set(value) = prefs.edit().putString(KEY_AAPT2_URL, value.trim()).apply()

    var d8JarUrl: String
        get() = prefs.getString(
            KEY_D8_JAR_URL,
            "https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.5.10/r8-8.5.10.jar"
        ) ?: ""
        set(value) = prefs.edit().putString(KEY_D8_JAR_URL, value.trim()).apply()

    fun loadCloudConfig(): CloudConfig {
        val json = prefs.getString(KEY_CLOUD_CONFIG, null) ?: return CloudConfig()
        return runCatching { gson.fromJson(json, CloudConfig::class.java) }.getOrDefault(CloudConfig())
    }

    fun saveCloudConfig(config: CloudConfig) {
        prefs.edit().putString(KEY_CLOUD_CONFIG, gson.toJson(config)).apply()
    }

    fun loadKeystores(): List<KeystoreConfig> {
        val json = prefs.getString(KEY_KEYSTORES, null) ?: return emptyList()
        val type = object : TypeToken<List<KeystoreConfig>>() {}.type
        return runCatching { gson.fromJson<List<KeystoreConfig>>(json, type) }.getOrDefault(emptyList())
    }

    fun saveKeystores(list: List<KeystoreConfig>) {
        prefs.edit().putString(KEY_KEYSTORES, gson.toJson(list)).apply()
    }

    companion object {
        private const val KEY_FONT_SIZE = "editor_font_size"
        private const val KEY_TAB_SIZE = "editor_tab_size"
        private const val KEY_WORD_WRAP = "editor_word_wrap"
        private const val KEY_ACTIVE_KEYSTORE = "active_keystore_id"
        private const val KEY_CLOUD_CONFIG = "cloud_config"
        private const val KEY_KEYSTORES = "keystores_json"
        private const val KEY_ANDROID_JAR_URL = "toolchain_android_jar_url"
        private const val KEY_AAPT2_URL = "toolchain_aapt2_url"
        private const val KEY_D8_JAR_URL = "toolchain_d8_jar_url"
    }
}
