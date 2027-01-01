package com.shuli.reader.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.shuli.reader.MainActivity
import com.shuli.reader.R

/**
 * Wi-Fi 传书通知栏控制器：
 * - 服务运行期间常驻一条**可主动划掉**的通知（`ongoing = false`）；
 * - `deleteIntent` 与「停止服务」操作按钮统一广播 [ACTION_STOP]，
 *   只有用户主动划掉通知或点击停止时才会关闭 HTTP 服务。
 */
object WifiTransferNotification {
    const val CHANNEL_ID = "wifi_transfer"
    const val NOTIFICATION_ID = 8899
    const val ACTION_STOP = "com.shuli.reader.action.STOP_WIFI_TRANSFER"

    @Volatile
    private var activeServer: WifiTransferServer? = null

    fun attach(server: WifiTransferServer) {
        activeServer = server
    }

    fun detachIfSame(server: WifiTransferServer) {
        if (activeServer === server) {
            activeServer = null
        }
    }

    fun stopActiveServer(context: Context) {
        val server = activeServer
        if (server != null) {
            server.stop()
        } else {
            cancel(context)
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wi-Fi 传书与字体",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "局域网传书服务运行状态，划掉通知即可停止服务"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    fun showOrUpdate(
        context: Context,
        url: String,
        sessionBooks: Int,
        sessionFonts: Int,
    ) {
        val appCtx = context.applicationContext
        if (!canPostNotifications(appCtx)) return
        ensureChannel(appCtx)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val openIntent = Intent(appCtx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            appCtx,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(appCtx, WifiTransferStopReceiver::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getBroadcast(
            appCtx,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val summary = formatNotificationSummary(url, sessionBooks, sessionFonts)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(appCtx, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(appCtx)
        }

        val action = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(appCtx, R.drawable.ic_stat_shuli),
            "停止服务",
            stopPi,
        ).build()

        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_shuli)
            .setColor(0xFF1F75DB.toInt())
            .setContentTitle("Wi-Fi 传书运行中")
            .setContentText(summary)
            .setStyle(Notification.BigTextStyle().bigText("$summary\n划掉此通知或点击「停止服务」即可关闭"))
            .setContentIntent(openPi)
            .setDeleteIntent(stopPi)
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .addAction(action)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    fun cancel(context: Context) {
        val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID)
    }

    internal fun formatNotificationSummary(url: String, sessionBooks: Int, sessionFonts: Int): String =
        if (sessionBooks == 0 && sessionFonts == 0) {
            url
        } else {
            "$url · 本次收到 $sessionBooks 小说 / $sessionFonts 字体"
        }
}

class WifiTransferStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == WifiTransferNotification.ACTION_STOP) {
            WifiTransferNotification.stopActiveServer(context)
        }
    }
}
