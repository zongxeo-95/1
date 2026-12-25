package com.droidforge.ide.model

import java.io.File

enum class ProjectType(
    val id: String,
    val displayName: String,
    val shortBadge: String,
    val description: String,
    val defaultBuildMode: BuildMode,
    val supportsOffline: Boolean,
    val defaultOpenFile: String
) {
    JAVA_VIEWS(
        id = "java_views",
        displayName = "Java + XML (Android Views)",
        shortBadge = "JAVA",
        description = "Biên dịch siêu nhanh Offline hoặc Cloud Gradle",
        defaultBuildMode = BuildMode.OFFLINE,
        supportsOffline = true,
        defaultOpenFile = "app/src/main/java/{pkg}/MainActivity.java"
    ),
    KOTLIN_COMPOSE(
        id = "kotlin_compose",
        displayName = "Kotlin + Jetpack Compose",
        shortBadge = "COMPOSE",
        description = "UI hiện đại Material 3, build Cloud Gradle đầy đủ",
        defaultBuildMode = BuildMode.CLOUD,
        supportsOffline = false,
        defaultOpenFile = "app/src/main/java/{pkg}/MainActivity.kt"
    ),
    KOTLIN_VIEWS(
        id = "kotlin_views",
        displayName = "Kotlin + XML (Material 3)",
        shortBadge = "KOTLIN",
        description = "Dự án Kotlin tiêu chuẩn hỗ trợ Layout Designer",
        defaultBuildMode = BuildMode.CLOUD,
        supportsOffline = false,
        defaultOpenFile = "app/src/main/java/{pkg}/MainActivity.kt"
    ),
    WEBVIEW_APP(
        id = "webview",
        displayName = "HTML / CSS / JS → WebView APK",
        shortBadge = "WEB",
        description = "Đóng gói ứng dụng web thành APK gốc (Offline/Cloud)",
        defaultBuildMode = BuildMode.OFFLINE,
        supportsOffline = true,
        defaultOpenFile = "app/src/main/assets/www/index.html"
    );

    companion object {
        fun fromId(id: String): ProjectType = entries.firstOrNull { it.id == id } ?: JAVA_VIEWS
    }
}

enum class BuildMode(val label: String) {
    OFFLINE("Offline"),
    CLOUD("Cloud")
}

data class IdeProject(
    val id: String,
    val name: String,
    val packageName: String,
    val type: ProjectType,
    val minSdk: Int = 24,
    val targetSdk: Int = 35,
    val versionCode: Int = 1,
    val versionName: String = "1.0.0",
    val accentColor: String = "#4C8DFF",
    val rootPath: String,
    val lastOpened: Long = System.currentTimeMillis(),
    val preferredBuildMode: BuildMode = type.defaultBuildMode
) {
    val rootDir: File get() = File(rootPath)
    val apkOutputDir: File get() = File(rootDir, "build/outputs/apk")
    val layoutDir: File get() = File(rootDir, "app/src/main/res/layout")
    val webAssetsDir: File get() = File(rootDir, "app/src/main/assets/www")

    fun latestApk(): File? =
        apkOutputDir.takeIf { it.exists() }
            ?.walkTopDown()
            ?.filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            ?.maxByOrNull { it.lastModified() }
}

data class FileNode(
    val file: File,
    val depth: Int,
    var isExpanded: Boolean = false
) {
    val isDirectory: Boolean get() = file.isDirectory
    val name: String get() = file.name
    val path: String get() = file.absolutePath
}

data class EditorTab(
    val file: File,
    var content: String,
    var isDirty: Boolean = false,
    var cursorLine: Int = 0,
    var cursorColumn: Int = 0
)

enum class LogLevel { INFO, STEP, WARN, ERROR, SUCCESS }

data class BuildLogEntry(
    val level: LogLevel,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
    val filePath: String? = null,
    val line: Int? = null,
    val column: Int? = null
)

sealed class BuildEvent {
    data class Progress(val percent: Int, val stage: String) : BuildEvent()
    data class Log(val entry: BuildLogEntry) : BuildEvent()
    data class Finished(
        val success: Boolean,
        val apkFile: File? = null,
        val durationMs: Long = 0L,
        val errorSummary: String? = null,
        val signedWith: String? = null
    ) : BuildEvent()
}

data class KeystoreConfig(
    val id: String,
    val displayName: String,
    val path: String,
    val alias: String,
    val storePassword: String,
    val keyPassword: String,
    val isDebug: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class CloudConfig(
    val githubToken: String = "",
    val repoOwner: String = "",
    val repoName: String = "",
    val branch: String = "main",
    val workflowFile: String = "android-build.yml",
    val buildType: String = "debug"
) {
    val isConfigured: Boolean
        get() = githubToken.isNotBlank() && repoOwner.isNotBlank() && repoName.isNotBlank()
}
