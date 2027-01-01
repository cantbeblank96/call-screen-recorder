package com.callrecorder.screen.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.callrecorder.screen.IShizukuAudioService
import com.callrecorder.screen.i18n.L10n
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Manages Shizuku availability, permission status, and binding to [ShizukuAudioService].
 */
object ShizukuManager {

    const val SHIZUKU_PERMISSION_CODE = 2001

    @Volatile
    private var service: IShizukuAudioService? = null
    private var activeConnection: ServiceConnection? = null
    private var activeArgs: Shizuku.UserServiceArgs? = null
    private val bindMutex = Mutex()

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun isPermissionGranted(): Boolean {
        if (!isBinderAlive()) return false
        return try {
            if (Shizuku.isPreV11()) false
            else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestPermission() {
        if (isBinderAlive() && !isPermissionGranted()) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_CODE)
        }
    }

    fun getUid(): Int = try {
        if (isBinderAlive()) Shizuku.getUid() else -1
    } catch (_: Throwable) {
        -1
    }

    fun getOrBindServiceBlockingStatus(context: Context? = null): String {
        val current = service ?: return if (context != null) {
            L10n.t(context, "服务未连接", "Service not connected", "服務未連線")
        } else {
            "Service not connected"
        }
        return try {
            "${current.lastStatus} (written=${current.bytesWritten}B)"
        } catch (t: Throwable) {
            if (context != null) {
                L10n.t(context, "状态读取失败:${t.message}", "Status read failed: ${t.message}", "狀態讀取失敗:${t.message}")
            } else {
                "Status read failed: ${t.message}"
            }
        }
    }

    suspend fun getOrBindService(context: Context): IShizukuAudioService? {
        val fast = service
        if (fast != null && fast.asBinder().isBinderAlive) {
            return fast
        }
        if (!isPermissionGranted()) return null

        return bindMutex.withLock {
            val current = service
            if (current != null && current.asBinder().isBinderAlive) {
                return@withLock current
            }
            if (!isPermissionGranted()) return@withLock null

            val deferred = CompletableDeferred<IShizukuAudioService?>()
            val args = Shizuku.UserServiceArgs(
                ComponentName(context.packageName, ShizukuAudioService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("audio_service")
                .debuggable(false)
                .version(6)

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val iface = if (binder != null && binder.pingBinder()) {
                        IShizukuAudioService.Stub.asInterface(binder)
                    } else {
                        null
                    }
                    service = iface
                    if (!deferred.isCompleted) deferred.complete(iface)
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    service = null
                }
            }

            activeArgs = args
            activeConnection = conn

            try {
                Shizuku.bindUserService(args, conn)
            } catch (_: Throwable) {
                if (!deferred.isCompleted) deferred.complete(null)
            }

            withTimeoutOrNull(6000L) { deferred.await() }
        }
    }

    fun stopCaptureOnly() {
        try {
            service?.stopCapture()
        } catch (_: Throwable) {
        }
    }

    fun unbindService() {
        try {
            service?.stopCapture()
        } catch (_: Throwable) {
        }
        val args = activeArgs
        val conn = activeConnection
        service = null
        activeArgs = null
        activeConnection = null
        if (args != null && conn != null && isBinderAlive()) {
            try {
                Shizuku.unbindUserService(args, conn, true)
            } catch (_: Throwable) {
            }
        }
    }
}
