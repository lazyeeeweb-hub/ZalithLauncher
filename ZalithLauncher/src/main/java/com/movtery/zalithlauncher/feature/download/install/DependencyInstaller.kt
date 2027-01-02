package com.movtery.zalithlauncher.feature.download.install

import android.content.Context
import android.widget.Toast
import com.kdt.mcgui.ProgressLayout
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.feature.download.enums.DependencyType
import com.movtery.zalithlauncher.feature.download.enums.ModLoader
import com.movtery.zalithlauncher.feature.download.item.DependenciesInfoItem
import com.movtery.zalithlauncher.feature.download.item.ModVersionItem
import com.movtery.zalithlauncher.feature.download.platform.AbstractPlatformHelper
import com.movtery.zalithlauncher.feature.download.utils.ModLoaderUtils
import com.movtery.zalithlauncher.feature.log.Logging
import com.movtery.zalithlauncher.feature.version.VersionsManager
import com.movtery.zalithlauncher.task.Task
import com.movtery.zalithlauncher.task.TaskExecutors
import net.kdt.pojavlaunch.Tools
import java.io.File

/** Downloads the required dependencies of a mod, including dependencies of dependencies. */
object DependencyInstaller {
    private const val TAG = "DependencyInstaller"

    private class Target(val mcVersions: List<String>, val loaders: List<ModLoader>)

    /** Must be called on the UI thread, so the target instance is the one being installed to. */
    fun install(context: Context, helper: AbstractPlatformHelper, root: ModVersionItem, modsDir: File) {
        if (root.dependencies.none { it.dependencyType == DependencyType.REQUIRED }) return

        val info = VersionsManager.getCurrentVersion()?.getVersionInfo()
        val instanceLoaders = info?.loaderInfo?.mapNotNull { ModLoaderUtils.getModLoader(it.name) }.orEmpty()
        val target = Target(
            info?.minecraftVersion?.let { listOf(it) } ?: root.mcVersions,
            instanceLoaders.ifEmpty { root.modloaders }
        )
        val appContext = context.applicationContext
        val platform = helper.copy()

        Task.runTask {
            val visited = hashSetOf(root.projectId)
            val queue = ArrayDeque<DependenciesInfoItem>()
            queue.addAll(root.dependencies.filter { it.dependencyType == DependencyType.REQUIRED })
            val failed = mutableListOf<String>()

            while (queue.isNotEmpty()) {
                val dependency = queue.removeFirst()
                if (!visited.add(dependency.projectId)) continue

                val version = runCatching { pickVersion(platform, dependency, target) }
                    .onFailure { Logging.e(TAG, Tools.printToString(it)) }
                    .getOrNull()
                if (version == null) {
                    failed.add(dependency.title)
                    continue
                }
                queue.addAll(version.dependencies.filter { it.dependencyType == DependencyType.REQUIRED })
                download(version, modsDir)
            }

            if (failed.isNotEmpty()) {
                TaskExecutors.runInUIThread {
                    Toast.makeText(
                        appContext,
                        "No compatible version found for: ${failed.joinToString()}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.onThrowable { e -> Logging.e(TAG, Tools.printToString(e)) }.execute()
    }

    private fun pickVersion(
        helper: AbstractPlatformHelper,
        dependency: DependenciesInfoItem,
        target: Target
    ): ModVersionItem? {
        val candidates = helper.getVersions(dependency, false)
            ?.filterIsInstance<ModVersionItem>()
            ?.filter { version -> version.mcVersions.any { it in target.mcVersions } }
            ?: return null

        // Quilt instances can also run Fabric builds, but native Quilt builds come first.
        val loaderOrder = target.loaders.toMutableList()
        if (ModLoader.QUILT in loaderOrder) loaderOrder.add(ModLoader.FABRIC)
        if (loaderOrder.isEmpty()) return null

        for (loader in loaderOrder) {
            val best = candidates.filter { loader in it.modloaders }
                .sortedWith(compareBy<ModVersionItem> { it.versionType.ordinal }
                    .thenByDescending { it.uploadDate })
                .firstOrNull()
            if (best != null) return best
        }
        return null
    }

    private fun download(version: ModVersionItem, modsDir: File) {
        // The name comes from the server, so keep only its last path component.
        val targetFile = File(modsDir, File(version.fileName).name)
        if (targetFile.exists() || File(modsDir, "${targetFile.name}.disabled").exists()) return

        val progressKey = targetFile.absolutePath
        TaskExecutors.runInUIThread {
            ProgressLayout.setProgress(progressKey, 0, R.string.generic_waiting)
            InstallHelper.downloadFile(version, targetFile, progressKey)
        }
    }
}
