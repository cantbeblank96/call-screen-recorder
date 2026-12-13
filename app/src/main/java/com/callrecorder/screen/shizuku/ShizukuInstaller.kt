package com.callrecorder.screen.shizuku

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

enum class ShizukuSetupStage {
    NOT_INSTALLED,
    INSTALLED_NOT_RUNNING,
    RUNNING_NOT_AUTHORIZED,
    READY
}

/**
 * Handles offline one-tap installation of the bundled official Shizuku APK (assets/shizuku.apk)
 * and guides users through the 3-step setup flow.
 */
object ShizukuInstaller {

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val BUNDLED_ASSET_NAME = "shizuku.apk"

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun getStage(context: Context): ShizukuSetupStage {
        if (!isShizukuInstalled(context)) return ShizukuSetupStage.NOT_INSTALLED
        if (!ShizukuManager.isBinderAlive()) return ShizukuSetupStage.INSTALLED_NOT_RUNNING
        if (!ShizukuManager.isPermissionGranted()) return ShizukuSetupStage.RUNNING_NOT_AUTHORIZED
        return ShizukuSetupStage.READY
    }

    fun hasBundledApk(context: Context): Boolean {
        return try {
            context.assets.open(BUNDLED_ASSET_NAME).use { true }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Extracts bundled assets/shizuku.apk to cache and launches Android's package installer.
     * Returns true if installer intent was launched, false if user needs to allow unknown sources first.
     */
    fun launchBundledInstaller(context: Context): Result<Boolean> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(permIntent)
                return@runCatching false
            }

            val outDir = File(context.cacheDir, "apks").apply { mkdirs() }
            val outApk = File(outDir, "shizuku-bundled.apk")
            context.assets.open(BUNDLED_ASSET_NAME).use { input ->
                FileOutputStream(outApk).use { output ->
                    input.copyTo(output)
                }
            }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outApk
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            true
        }
    }

    fun openShizukuApp(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }
}
