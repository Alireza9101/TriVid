package com.alireza.ytdownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Sequential download queue in a foreground service.
 *
 * Intents: ENQUEUE (add + start if idle), CANCEL_CURRENT, REMOVE (waiting item),
 * RETRY (failed/cancelled item), CLEAR_FINISHED. The queue lives in
 * [QueueState] so the UI always sees per-item status, speed and ETA.
 * Downloads run one at a time: yt-dlp processes are heavy and sequential
 * execution keeps speed, battery and error handling predictable.
 */
class DownloadService : Service() {
    private fun strings(): Strings = stringsOf(SettingsStore.load(this).language)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var processing = false
    @Volatile private var currentId: String? = null
    @Volatile private var cancelRequestedFor: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        when (intent?.action) {
            ACTION_ENQUEUE -> {
                val item = itemFromIntent(intent) ?: run { stopIfIdle(); return START_NOT_STICKY }
                QueueState.flow.value = QueueLogic.enqueue(QueueState.flow.value, item)
                startProcessing()
            }
            ACTION_CANCEL_CURRENT -> {
                val id = intent.getStringExtra(EXTRA_ITEM_ID) ?: currentId
                if (id != null && id == currentId) {
                    cancelRequestedFor = id
                    Engine.cancel(processIdOf(id))
                } else if (id != null) {
                    QueueState.flow.value = QueueLogic.remove(QueueState.flow.value, id)
                }
            }
            ACTION_REMOVE -> intent.getStringExtra(EXTRA_ITEM_ID)?.let { id ->
                if (id == currentId) {
                    cancelRequestedFor = id
                    Engine.cancel(processIdOf(id))
                } else {
                    QueueState.flow.value = QueueLogic.remove(QueueState.flow.value, id)
                }
            }
            ACTION_RETRY -> intent.getStringExtra(EXTRA_ITEM_ID)?.let { id ->
                QueueState.flow.value = QueueLogic.retry(QueueState.flow.value, id)
                startProcessing()
            }
            ACTION_CLEAR_FINISHED -> {
                QueueState.flow.value = QueueLogic.clearFinished(QueueState.flow.value)
            }
            else -> startProcessing()
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun stopIfIdle() {
        if (!processing && QueueLogic.nextWaiting(QueueState.flow.value) == null) {
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun processIdOf(itemId: String) = "dl-$itemId"

    @Synchronized
    private fun startProcessing() {
        if (processing) return
        if (QueueLogic.nextWaiting(QueueState.flow.value) == null) return
        processing = true
        // Foreground immediately so Android does not kill us mid-download.
        val first = QueueLogic.nextWaiting(QueueState.flow.value)
        startForegroundCompat(notification(first, indeterminate = true))
        scope.launch { processLoop() }
    }

    private suspend fun processLoop() {
        try {
            while (true) {
                val item = QueueLogic.nextWaiting(QueueState.flow.value) ?: break
                currentId = item.id
                cancelRequestedFor = null
                runItem(item)
                currentId = null
            }
        } finally {
            processing = false
            currentId = null
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun runItem(item: QueueItem) {
        val settings = SettingsStore.load(this)
        val option = QualityOption(
            id = item.optionId, label = item.optionLabel, detail = "",
            selector = item.selector, audioOnly = item.audioOnly,
            estimatedBytes = item.estimatedBytes
        )
        updateItem(item.id) {
            it.copy(status = QueueStatus.RUNNING, percent = 0f, etaSec = -1, error = null)
        }
        DownloadState.flow.value = DlState.Running(
            item.title, 0f, -1, item.audioOnly, item.platform,
            totalBytes = item.estimatedBytes
        )
        notify(notification(item.copy(status = QueueStatus.RUNNING), indeterminate = true))

        val meter = SpeedMeter(item.estimatedBytes)
        var lastShownPercent = -1
        var lastNotifyMs = 0L
        try {
            val result = Engine.download(
                this, item.url, option, item.platform, processIdOf(item.id), settings
            ) { percent, eta ->
                val now = System.currentTimeMillis()
                val speed = meter.sample(percent, now)
                val downloaded = meter.downloadedBytes(percent)
                updateItem(item.id) {
                    it.copy(
                        percent = percent, etaSec = eta,
                        speedBytesPerSec = speed, downloadedBytes = downloaded
                    )
                }
                DownloadState.flow.value = DlState.Running(
                    item.title, percent, eta, item.audioOnly, item.platform,
                    speedBytesPerSec = speed, downloadedBytes = downloaded,
                    totalBytes = item.estimatedBytes
                )
                val p = percent.toInt()
                if (p != lastShownPercent && now - lastNotifyMs > 700) {
                    lastShownPercent = p; lastNotifyMs = now
                    val current = QueueState.flow.value.firstOrNull { it.id == item.id } ?: item
                    notify(notification(current, indeterminate = false))
                }
            }
            if (cancelRequestedFor == item.id) {
                markCancelled(item)
                return
            }
            History.add(
                this,
                HistoryItem(
                    title = item.title, fileName = result.fileName,
                    at = System.currentTimeMillis(), sizeBytes = result.sizeBytes,
                    audioOnly = item.audioOnly, platform = item.platform,
                    url = item.url, uri = result.uri,
                    optionId = item.optionId, optionLabel = item.optionLabel,
                    selector = item.selector,
                    durationSec = item.durationSec, thumbnailUrl = item.thumbnailUrl
                )
            )
            updateItem(item.id) {
                it.copy(
                    status = QueueStatus.DONE, percent = 100f, etaSec = 0,
                    speedBytesPerSec = 0, downloadedBytes = result.sizeBytes,
                    fileName = result.fileName
                )
            }
            DownloadState.flow.value = DlState.Done(item.title, result.fileName, item.platform)
            notify(doneNotification(item, result.fileName, result.extraFiles.size))
        } catch (e: Throwable) {
            if (cancelRequestedFor == item.id) {
                markCancelled(item)
            } else {
                val message = Engine.friendlyError(e, item.platform, settings.language)
                updateItem(item.id) {
                    it.copy(status = QueueStatus.FAILED, error = message, speedBytesPerSec = 0)
                }
                DownloadState.flow.value = DlState.Failed(message, item.platform)
                notify(errorNotification(item, message))
            }
        }
    }

    private fun markCancelled(item: QueueItem) {
        updateItem(item.id) {
            it.copy(status = QueueStatus.CANCELLED, speedBytesPerSec = 0, etaSec = -1)
        }
        DownloadState.flow.value = DlState.Cancelled(item.platform)
    }

    private fun updateItem(id: String, change: (QueueItem) -> QueueItem) {
        QueueState.flow.value = QueueLogic.update(QueueState.flow.value, id, change)
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    // ------------------------------------------------------------- notifications

    private fun startForegroundCompat(n: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else startForeground(NOTIF_ID, n)
        }
    }

    private fun notify(n: Notification) = runCatching {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }

    private fun ensureChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(CHANNEL) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL, strings().notifChannel, NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun notification(item: QueueItem?, indeterminate: Boolean): Notification {
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, DownloadService::class.java)
                .setAction(ACTION_CANCEL_CURRENT)
                .putExtra(EXTRA_ITEM_ID, item?.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val queue = QueueState.flow.value
        val waiting = queue.count { it.status == QueueStatus.WAITING }
        val percent = item?.percent?.toInt() ?: 0
        val t = strings()
        val speed = item?.let { formatSpeed(it.speedBytesPerSec, t.lang) }.orEmpty()
        val sub = buildString {
            if (indeterminate) append(t.notifPreparing)
            else append(percentText(percent, t.lang))
            if (speed.isNotBlank()) append(" • $speed")
            if (waiting > 0) append(" • " + t.fmt(t.notifInQueue, localDigits(waiting.toString(), t.lang)))
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(
                if (item != null) t.fmt(t.notifDownloadingFrom, item.platform.label(t.lang))
                else t.appName
            )
            .setContentText(item?.title ?: "")
            .setSubText(sub)
            .setProgress(100, percent, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, t.cancel, cancelIntent)
            .build()
    }

    private fun doneNotification(item: QueueItem, fileName: String, extras: Int): Notification {
        val t = strings()
        val extraText = if (extras > 0)
            "\n" + t.fmt(t.notifExtras, localDigits(extras.toString(), t.lang)) else ""
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(t.notifDoneTitle)
            .setContentText(item.title)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    item.title + "\n" +
                        t.fmt(t.notifSavedTo, item.platform.folder, fileName) + extraText
                )
            )
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
    }

    private fun errorNotification(item: QueueItem, message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(strings().notifFailedTitle)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${item.title}\n$message"))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 42
        const val ACTION_ENQUEUE = "com.alireza.ytdownloader.ENQUEUE"
        const val ACTION_CANCEL_CURRENT = "com.alireza.ytdownloader.CANCEL"
        const val ACTION_REMOVE = "com.alireza.ytdownloader.REMOVE"
        const val ACTION_RETRY = "com.alireza.ytdownloader.RETRY"
        const val ACTION_CLEAR_FINISHED = "com.alireza.ytdownloader.CLEAR_FINISHED"
        const val EXTRA_ITEM_ID = "itemId"
        const val EXTRA_URL = "url"; const val EXTRA_TITLE = "title"
        const val EXTRA_ID = "id"; const val EXTRA_LABEL = "label"
        const val EXTRA_SELECTOR = "selector"; const val EXTRA_AUDIO = "audio"
        const val EXTRA_PLATFORM = "platform"; const val EXTRA_ESTIMATED = "estimated"
        const val EXTRA_DURATION = "duration"; const val EXTRA_THUMB = "thumb"

        fun enqueue(
            context: Context, url: String, title: String,
            option: QualityOption, platform: Platform,
            durationSec: Int = 0, thumbnailUrl: String = ""
        ) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_ENQUEUE
                putExtra(EXTRA_ITEM_ID, System.currentTimeMillis().toString() + "-" +
                    (url.hashCode() and 0xffff))
                putExtra(EXTRA_URL, url); putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ID, option.id); putExtra(EXTRA_LABEL, option.label)
                putExtra(EXTRA_SELECTOR, option.selector); putExtra(EXTRA_AUDIO, option.audioOnly)
                putExtra(EXTRA_PLATFORM, platform.id)
                putExtra(EXTRA_ESTIMATED, option.estimatedBytes)
                putExtra(EXTRA_DURATION, durationSec)
                putExtra(EXTRA_THUMB, thumbnailUrl)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelCurrent(context: Context, itemId: String? = null) =
            send(context, ACTION_CANCEL_CURRENT, itemId)

        fun remove(context: Context, itemId: String) = send(context, ACTION_REMOVE, itemId)

        fun retry(context: Context, itemId: String) {
            // Only start as foreground service when there is real work, so we
            // never violate the startForeground deadline on a no-op retry.
            val item = QueueState.flow.value.firstOrNull { it.id == itemId } ?: return
            if (item.status != QueueStatus.FAILED && item.status != QueueStatus.CANCELLED) return
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_RETRY; putExtra(EXTRA_ITEM_ID, itemId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun clearFinished(context: Context) = send(context, ACTION_CLEAR_FINISHED, null)

        private fun send(context: Context, action: String, itemId: String?) {
            runCatching {
                context.startService(
                    Intent(context, DownloadService::class.java)
                        .setAction(action).putExtra(EXTRA_ITEM_ID, itemId)
                )
            }
        }

        private fun itemFromIntent(intent: Intent): QueueItem? {
            val url = intent.getStringExtra(EXTRA_URL) ?: return null
            return QueueItem(
                id = intent.getStringExtra(EXTRA_ITEM_ID)
                    ?: System.currentTimeMillis().toString(),
                url = url,
                title = intent.getStringExtra(EXTRA_TITLE) ?: "Video",
                platform = Platform.fromId(intent.getStringExtra(EXTRA_PLATFORM)),
                optionId = intent.getStringExtra(EXTRA_ID) ?: "vbest",
                optionLabel = intent.getStringExtra(EXTRA_LABEL) ?: "",
                selector = intent.getStringExtra(EXTRA_SELECTOR) ?: "bv*+ba/b",
                audioOnly = intent.getBooleanExtra(EXTRA_AUDIO, false),
                estimatedBytes = intent.getLongExtra(EXTRA_ESTIMATED, 0),
                durationSec = intent.getIntExtra(EXTRA_DURATION, 0),
                thumbnailUrl = intent.getStringExtra(EXTRA_THUMB) ?: ""
            )
        }
    }
}
