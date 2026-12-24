package dev.miclink

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import java.net.Socket
import java.util.UUID
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread

internal enum class Stage { IDLE, CONNECTING, LIVE, MUTING, MUTED, RESUMING }
internal data class Status(val stage: Stage, val host: String = "", val message: String = "")

// Main-thread only. Neither ticket nor commands are saved to disk.
internal object Session {
    const val START = "dev.miclink.START"
    const val MUTE = "dev.miclink.MUTE"
    const val RESUME = "dev.miclink.RESUME"
    const val STOP = "dev.miclink.STOP"
    var pending: Ticket? = null
    var revision = ""
    private var id = ""
    var listener: ((Status) -> Unit)? = null
    var level: ((Int) -> Unit)? = null
    var status = Status(Stage.IDLE)
        set(value) {
            field = value
            revision = UUID.randomUUID().toString()
            listener?.invoke(value)
        }

    fun begin(context: Context, ticket: Ticket) {
        if (status.stage != Stage.IDLE) return
        id = UUID.randomUUID().toString()
        pending = ticket
        status = Status(Stage.CONNECTING, ticket.host.hostAddress.orEmpty())
        try {
            context.startForegroundService(Intent(context, MicService::class.java).setAction(START))
        } catch (_: RuntimeException) {
            pending = null
            status = Status(Stage.IDLE, message = "Откройте приложение и разрешите доступ к микрофону.")
        }
    }

    fun command(context: Context, action: String) = Intent(context, MicService::class.java)
        .setAction(action).putExtra("revision", revision).putExtra("id", id)

    // Stop remains valid throughout a session, even during a state change.
    fun accepts(intent: Intent): Boolean = intent.getStringExtra("id") == id &&
        (intent.action == STOP || intent.getStringExtra("revision") == revision)
}

class MicService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var socket: Socket? = null
    private var loop: AudioLoop? = null
    private var wake: PowerManager.WakeLock? = null
    private val channel = "mic_session"
    private val notificationId = 23
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(channel, "Микрофон", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val stage = Session.status.stage
        val title = when (stage) {
            Stage.LIVE -> "Микрофон включён"
            Stage.MUTING -> "Выключаем микрофон…"
            Stage.MUTED -> "Микрофон выключен"
            Stage.RESUMING -> "Включаем микрофон…"
            else -> "Подключение к ПК…"
        }
        val builder = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_wave).setContentTitle(title)
            .setContentText(when (stage) {
                Stage.LIVE -> "Передаём звук на ПК по Wi-Fi"
                Stage.MUTED -> "Mute · связь с ПК сохранена"
                else -> "MicLink · Wi-Fi"
            })
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setShowWhen(false).setVisibility(Notification.VISIBILITY_PUBLIC)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        fun add(action: String, text: String) {
            val command = Session.command(this, action).setIdentifier(Session.revision)
            val pi = PendingIntent.getService(this, 0, command, flags)
            val item = Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_wave), text, pi)
            if (Build.VERSION.SDK_INT >= 31 && action == Session.RESUME) {
                item.setAuthenticationRequired(true)
            }
            builder.addAction(item.build())
        }
        if (stage == Stage.LIVE) add(Session.MUTE, "Mute")
        if (stage == Stage.MUTED) add(Session.RESUME, "Включить")
        add(Session.STOP, "Стоп")
        return builder.build()
    }

    private fun change(stage: Stage) {
        Session.status = Session.status.copy(stage = stage)
        if (notifications.areNotificationsEnabled()) {
            notifications.notify(notificationId, notification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Session.START && socket == null) {
            val ticket = Session.pending
            Session.pending = null
            if (ticket == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            try {
                startForeground(notificationId, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                wake = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MicLink:Stream")
                    .apply { setReferenceCounted(false) }
                val tcp = Socket()
                socket = tcp
                refresh.run()
                launch(tcp, ticket)
            } catch (_: RuntimeException) {
                finish("Не удалось запустить передачу. Проверьте разрешение на микрофон.")
            }
        } else if (socket == null) {
            stopSelf()
        } else if (intent != null && Session.accepts(intent)) {
            when (intent.action) {
                Session.STOP -> finish("Сеанс завершён. Для нового подключения запустите приёмник заново.")
                Session.MUTE -> if (Session.status.stage == Stage.LIVE) {
                    loop?.muted = true
                    change(Stage.MUTING)
                }
                Session.RESUME -> if (Session.status.stage == Stage.MUTED &&
                    !getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                    change(Stage.RESUMING)
                    loop?.muted = false
                }
            }
        }
        return START_NOT_STICKY
    }

    // Keep CPU scheduling available while the screen sleeps, including during Mute.
    // Time-bound each acquisition in case cleanup is interrupted.
    private val refresh = object : Runnable {
        override fun run() {
            if (socket == null) return
            wake?.acquire(15 * 60_000L)
            main.postDelayed(this, 10 * 60_000L)
        }
    }

    private fun launch(tcp: Socket, ticket: Ticket) {
        val pump = AudioLoop(::Microphone, { muted ->
            main.post {
                if (socket === tcp) change(if (muted) Stage.MUTED else Stage.LIVE)
            }
        }, { value ->
            main.post {
                if (socket === tcp && Session.status.stage == Stage.LIVE) Session.level?.invoke(value)
            }
        })
        loop = pump
        thread(name = "MicLink-stream") {
            var reason = "Связь прервана. Проверьте Wi-Fi и запустите приёмник заново."
            try {
                tcp.use {
                    connect(ticket, tcp).use { tls ->
                        thread(name = "MicLink-heartbeat", isDaemon = true) {
                            try {
                                while (!pump.stopped && tls.inputStream.read() == '.'.code) { }
                            } catch (_: Exception) {
                                // Disconnect or heartbeat timeout.
                            } finally {
                                pump.stopped = true
                                runCatching { tcp.close() }
                            }
                        }
                        pump.send(tls.outputStream)
                    }
                }
            } catch (_: SSLHandshakeException) {
                reason = "Не удалось подтвердить сертификат ПК. Проверьте QR-код и время на телефоне."
            } catch (_: SecurityException) {
                reason = "Проверьте доступ к микрофону и локальной сети."
            } catch (_: IllegalStateException) {
                reason = "Микрофон недоступен. Закройте другие приложения записи и повторите подключение."
            } catch (_: Exception) {
                // A failed session always ends. Never log the QR payload or audio.
            } finally {
                main.post { if (socket === tcp) finish(reason) }
            }
        }
    }

    private fun cleanup() {
        main.removeCallbacks(refresh)
        loop?.stopped = true
        loop = null
        val tcp = socket
        socket = null
        if (tcp != null) thread { runCatching { tcp.close() } }
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    private fun finish(message: String) {
        cleanup()
        stopForeground(STOP_FOREGROUND_REMOVE)
        Session.status = Status(Stage.IDLE, message = message)
        stopSelf()
    }

    override fun onDestroy() {
        if (socket != null) {
            cleanup()
            Session.status = Status(Stage.IDLE, message = "Сеанс завершён.")
        }
        super.onDestroy()
    }
}
