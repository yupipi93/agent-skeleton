package com.example.myapp

// Template from the kit skill android-apk-cloud-build. It uses the app's own Prefs (server
// origin), Http (GET with a size cap), NotifyProtocol (parseBuild, isNewer, apkProblem,
// ID_INSTALL / ID_UPDATE) and Notifier (manager, postInstallPrompt): see
// references/webview-shell.md and references/in-app-update.md. Declare in the manifest:
// <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" /> and
// <receiver android:name=".UpdateReceiver" android:exported="false" />.

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/**
 * In-app update: the app downloads the server's APK itself (its own connection, the
 * one that already reaches the server, also over a VPN or tailnet) and hands it to the system installer
 * through a PackageInstaller session. Android then asks the owner to confirm (and, the first
 * time, to allow installs from this app).
 */
object Updater {
    private const val TAG = "MyAppUpdate"
    private const val MAX_APK_BYTES = 64 * 1024 * 1024
    /** A started update counts as running until the installer's final answer, at most this long. */
    private const val RUNNING_MAX_MS = 3 * 60_000L
    @Volatile private var startedAt = 0L
    /** The session waiting for the owner's answer, or -1. */
    @Volatile private var activeSession = -1

    fun busy(): Boolean = startedAt != 0L && System.currentTimeMillis() - startedAt < RUNNING_MAX_MS

    /** Nothing reached the installer (no newer build, a failed download or session). */
    fun finished() {
        startedAt = 0L
        activeSession = -1
    }

    /** The installer answered for good for `sessionId`. An answer for an older session (its
     * dialog left open past the cap) does not end the current one (an audit). */
    fun finished(sessionId: Int): Boolean {
        if (sessionId != -1 && activeSession != -1 && sessionId != activeSession) return false
        finished()
        return true
    }

    /** Starts an update from the foreground (a button, a notification tap). Never throws.
     * Installs only a build newer than this one, checked against what the server published. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        val base = Prefs(app).serverUrl
        if (base == null) {
            toast(app, "Set the server address in Settings first")
            return
        }
        synchronized(this) {
            if (busy()) {
                toast(app, "An update is already running")
                return
            }
            startedAt = System.currentTimeMillis()
        }
        Thread({
            var committed = false
            try {
                val build = NotifyProtocol.parseBuild(Http.get("$base/api/app/android"), base)
                    ?: throw IllegalStateException("the server has no published APK")
                if (!NotifyProtocol.isNewer(build, BuildConfig.VERSION_CODE.toLong())) {
                    toast(app, "You already have the latest version")
                    return@Thread
                }
                toast(app, "Downloading ${build.versionName}...")
                val bytes = Http.Call(build.url, 60_000, MAX_APK_BYTES).bytes()
                NotifyProtocol.apkProblem(bytes, build)?.let { throw IllegalStateException(it) }
                install(app, bytes)
                committed = true
            } catch (e: Exception) {
                Log.w(TAG, "update failed", e)
                toast(app, "Could not update: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                if (!committed) finished()
            }
        }, "app-update").start()
    }

    private fun install(ctx: Context, bytes: ByteArray) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app.apk", 0, bytes.size.toLong()).use { out ->
                    out.write(bytes)
                    session.fsync(out)
                }
                val intent = Intent(ctx, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION)
                // The installer adds its status to this intent, so it must be mutable (explicit target).
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(ctx, id, intent, flags)
                // The 3-minute cap counts from here, not from before the download (an audit).
                activeSession = id
                startedAt = System.currentTimeMillis()
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            // A session that never committed would linger until the system cleans it.
            try {
                installer.abandonSession(id)
            } catch (ignored: Exception) {
                // already gone
            }
            throw e
        }
    }

    fun toast(ctx: Context, text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, text, Toast.LENGTH_LONG).show() }
    }
}

/** The installer's answer: open its confirmation screen, or say why it failed. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm == null) {
                    Updater.finished(sessionId)
                    Updater.toast(context, "The installer did not answer")
                    return
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Android may block this start when the app is not on screen (the owner switched
                // app during the download) without saying so: the notification is the way back.
                Notifier.postInstallPrompt(context, confirm)
                try {
                    context.startActivity(confirm)
                } catch (e: Exception) {
                    Log.i("MyAppUpdate", "confirmation left to the notification: ${e.message}")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Updater.finished(sessionId)
                Notifier.manager(context).cancel(NotifyProtocol.ID_INSTALL)
                Updater.toast(context, "My App updated")
            }
            else -> {
                // Only the current session's answer clears its prompt.
                if (Updater.finished(sessionId)) Notifier.manager(context).cancel(NotifyProtocol.ID_INSTALL)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    Updater.toast(context, "Could not install${if (msg.isNullOrBlank()) "" else ": $msg"}")
                }
            }
        }
    }

    companion object {
        const val ACTION = "com.example.myapp.UPDATE_STATUS"
    }
}
