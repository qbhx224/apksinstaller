package com.yg.apksinstaller.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import java.util.concurrent.ConcurrentHashMap

internal data class SessionCallbacks(
    val onUserAction: (Intent) -> Unit,
    val onFinished: (status: Int, message: String?) -> Unit,
)

internal object SessionInstallBus {
    private val listeners = ConcurrentHashMap<Int, SessionCallbacks>()

    fun register(sessionId: Int, callbacks: SessionCallbacks) {
        listeners[sessionId] = callbacks
    }

    fun unregister(sessionId: Int) {
        listeners.remove(sessionId)
    }

    fun dispatch(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val callbacks = listeners[sessionId]

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirmIntent != null) {
                if (callbacks != null) {
                    callbacks.onUserAction(confirmIntent)
                } else {
                    runCatching {
                        confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(confirmIntent)
                    }
                }
            } else {
                callbacks?.onFinished(PackageInstaller.STATUS_FAILURE, "系统未返回安装确认页面")
            }
            return
        }

        callbacks?.onFinished(status, message)
    }
}

class SessionInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        SessionInstallBus.dispatch(context, intent)
    }
}
