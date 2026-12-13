package com.callrecorder.screen.shizuku

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Looper
import android.os.Process

/**
 * Prepares a valid Context whose opPackageName and AttributionSource match `com.android.shell`
 * (UID 2000), preventing AppOps SecurityException when AudioRecord runs inside a Shizuku UserService
 * on Android 12+.
 */
object ShellContextHelper {

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
    fun createShellContext(): Context? {
        return try {
            if (Looper.getMainLooper() == null) {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            }
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = try {
                atClass.getMethod("currentActivityThread").invoke(null)
            } catch (_: Throwable) {
                null
            }
            val activityThread = currentAt ?: atClass.getMethod("systemMain").invoke(null)

            val uid = Process.myUid()
            val targetPkg = if (uid == 2000) "com.android.shell" else "android"

            // Always ensure mBoundApplication carries targetPkg
            try {
                val appInfo = ApplicationInfo().apply { packageName = targetPkg }
                val appBindDataClass = Class.forName("android.app.ActivityThread\$AppBindData")
                val appBindData = appBindDataClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                appBindDataClass.getDeclaredField("appInfo").apply { isAccessible = true }.set(appBindData, appInfo)
                appBindDataClass.getDeclaredField("processName").apply { isAccessible = true }.set(appBindData, targetPkg)
                atClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(activityThread, appBindData)
            } catch (_: Throwable) {
            }

            val sysCtx = atClass.getMethod("getSystemContext").invoke(activityThread) as Context
            val shellCtx = sysCtx.createPackageContext(targetPkg, Context.CONTEXT_IGNORE_SECURITY)

            val ctxImplClass = Class.forName("android.app.ContextImpl")
            try {
                ctxImplClass.getDeclaredField("mOpPackageName").apply { isAccessible = true }.set(shellCtx, targetPkg)
            } catch (_: Throwable) {
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    val attrSource = AttributionSource.Builder(uid)
                        .setPackageName(targetPkg)
                        .build()
                    ctxImplClass.getDeclaredField("mAttributionSource").apply { isAccessible = true }.set(shellCtx, attrSource)
                } catch (_: Throwable) {
                }
            }
            shellCtx
        } catch (_: Throwable) {
            null
        }
    }
}
