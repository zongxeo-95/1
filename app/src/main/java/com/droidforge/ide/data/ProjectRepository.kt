package com.droidforge.ide.data

import android.content.Context
import android.net.Uri
import com.droidforge.ide.DroidForgeApp
import com.droidforge.ide.model.BuildMode
import com.droidforge.ide.model.FileNode
import com.droidforge.ide.model.IdeProject
import com.droidforge.ide.model.ProjectType
import com.droidforge.ide.templates.ProjectTemplates
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class ProjectRepository {

    private val projectsDir: File get() = DroidForgeApp.instance.projectsDir
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun listProjects(): List<IdeProject> {
        if (!projectsDir.exists()) return emptyList()
        return projectsDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir -> loadProjectMeta(dir) }
            ?.sortedByDescending { it.lastOpened }
            ?: emptyList()
    }

    fun getProjectById(id: String): IdeProject? {
        val dir = File(projectsDir, id)
        return if (dir.exists()) loadProjectMeta(dir) else null
    }

    fun createProject(
        name: String,
        packageName: String,
        type: ProjectType,
        minSdk: Int = 24,
        targetSdk: Int = 35,
        accentColor: String = "#4C8DFF"
    ): IdeProject {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "app" }
        val id = "${slug}_${UUID.randomUUID().toString().take(6)}"
        val rootDir = File(projectsDir, id)
        val project = IdeProject(
            id = id,
            name = name.trim(),
            packageName = packageName.trim(),
            type = type,
            minSdk = minSdk,
            targetSdk = targetSdk,
            accentColor = accentColor,
            rootPath = rootDir.absolutePath,
            lastOpened = System.currentTimeMillis(),
            preferredBuildMode = type.defaultBuildMode
        )
        ProjectTemplates.generateFiles(project)
        saveProjectMeta(project)
        return project
    }

    fun saveProjectMeta(project: IdeProject) {
        val metaFile = File(project.rootDir, META_PATH)
        metaFile.parentFile?.mkdirs()
        metaFile.writeText(gson.toJson(project))
    }

    fun touchOpened(project: IdeProject): IdeProject {
        val updated = project.copy(lastOpened = System.currentTimeMillis())
        saveProjectMeta(updated)
        return updated
    }

    fun updateBuildMode(project: IdeProject, mode: BuildMode): IdeProject {
        val updated = project.copy(preferredBuildMode = mode)
        saveProjectMeta(updated)
        return updated
    }

    fun deleteProject(project: IdeProject) {
        project.rootDir.deleteRecursively()
    }

    fun importZipProject(context: Context, uri: Uri, displayName: String): IdeProject {
        val id = "import_${UUID.randomUUID().toString().take(6)}"
        val targetDir = File(projectsDir, id).apply { mkdirs() }
        val canonicalTarget = targetDir.canonicalPath + File.separator

        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val outFile = File(targetDir, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalTarget)) {
                        throw SecurityException("Phát hiện đường dẫn ZIP không hợp lệ: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { out -> zip.copyTo(out) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } ?: error("Không thể mở tệp ZIP")

        // Detect project type from extracted structure
        val hasCompose = targetDir.walkTopDown().any { it.isFile && it.name.endsWith(".kt") && runCatching { it.readText().contains("setContent") }.getOrDefault(false) }
        val hasKotlin = targetDir.walkTopDown().any { it.isFile && it.name.endsWith(".kt") }
        val hasWeb = File(targetDir, "app/src/main/assets/www/index.html").exists()
        val type = when {
            hasWeb -> ProjectType.WEBVIEW_APP
            hasCompose -> ProjectType.KOTLIN_COMPOSE
            hasKotlin -> ProjectType.KOTLIN_VIEWS
            else -> ProjectType.JAVA_VIEWS
        }
        val project = IdeProject(
            id = id,
            name = displayName.removeSuffix(".zip").ifBlank { "Imported App" },
            packageName = "com.example.imported",
            type = type,
            rootPath = targetDir.absolutePath
        )
        saveProjectMeta(project)
        return project
    }

    fun buildFileTree(root: File, expandedPaths: Set<String>): List<FileNode> {
        val result = mutableListOf<FileNode>()
        fun walk(dir: File, depth: Int) {
            val children = dir.listFiles()
                ?.filterNot { it.name == ".droidforge" || it.name == ".git" }
                ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                ?: return
            for (child in children) {
                val expanded = child.isDirectory && expandedPaths.contains(child.absolutePath)
                result.add(FileNode(child, depth, expanded))
                if (expanded) {
                    walk(child, depth + 1)
                }
            }
        }
        walk(root, 0)
        return result
    }

    private fun loadProjectMeta(dir: File): IdeProject? {
        val metaFile = File(dir, META_PATH)
        if (!metaFile.exists()) return null
        return runCatching {
            val parsed = gson.fromJson(metaFile.readText(), IdeProject::class.java)
            parsed.copy(rootPath = dir.absolutePath)
        }.getOrNull()
    }

    companion object {
        private const val META_PATH = ".droidforge/project.json"
    }
}
