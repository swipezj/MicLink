package dev.miclink

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class MainActivity : ComponentActivity() {
    private val mint = Color.rgb(98, 236, 196)
    private val ink = Color.rgb(12, 21, 28)
    private val secondary = Color.rgb(178, 197, 207)
    private var ticket: Ticket? = null
    private lateinit var stop: Button
    private var requestedNotifications = false
    private lateinit var action: Button
    private lateinit var heading: TextView
    private lateinit var detail: TextView
    private lateinit var reset: TextView
    private lateinit var level: ProgressBar

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(ink); isFillViewport = true }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(56), dp(28), dp(44))
        }
        scroll.addView(panel)
        fun label(value: String, size: Float, color: Int, top: Int): TextView {
            return TextView(this).apply {
                text = value
                textSize = size
                setTextColor(color)
                setPadding(0, dp(top), 0, 0)
                panel.addView(this)
            }
        }
        label("MICLINK   0.2   /   WI-FI", 14f, mint, 0).letterSpacing = 0.13f
        heading = label("", 32f, Color.WHITE, 32).apply { setTypeface(null, Typeface.BOLD) }
        detail = label("", 17f, secondary, 12).apply { minLines = 3 }
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 32768
            progressTintList = android.content.res.ColorStateList.valueOf(mint)
            contentDescription = "Уровень микрофона"
            panel.addView(this, -1, dp(36))
        }
        label("48 кГц    /    16 бит    /    моно", 14f, secondary, 4)
        action = Button(this).apply {
            isAllCaps = false
            textSize = 17f
            setTextColor(ink)
            setOnClickListener {
                when {
                    Session.status.stage == Stage.LIVE -> command(Session.MUTE)
                    Session.status.stage == Stage.MUTED -> command(Session.RESUME)
                    Session.status.stage == Stage.CONNECTING -> command(Session.STOP)
                    Session.status.stage != Stage.IDLE -> Unit
                    ticket == null -> scan()
                    else -> requestAccess()
                }
            }
            panel.addView(this, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(38) })
        }
        stop = Button(this).apply {
            isAllCaps = false
            textSize = 16f
            text = "Завершить сеанс"
            setTextColor(Color.rgb(255, 164, 151))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.rgb(122, 80, 78))
            }
            setOnClickListener { command(Session.STOP) }
            panel.addView(this, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        }
        reset = label("Сканировать другой код", 16f, mint, 18).apply {
            gravity = Gravity.CENTER
            setOnClickListener { idle(); scan() }
        }
        setContentView(scroll)
        render(Session.status)
    }

    private fun show(title: String, subtitle: String, button: String) {
        heading.text = title
        detail.text = subtitle
        action.text = button
        action.isEnabled = Session.status.stage != Stage.MUTING && Session.status.stage != Stage.RESUMING
        action.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(if (Session.status.stage == Stage.LIVE) Color.rgb(255, 174, 123) else mint)
        }
        reset.visibility = if (ticket != null) View.VISIBLE else View.GONE
        stop.visibility = if (Session.status.stage in listOf(Stage.LIVE, Stage.MUTED, Stage.MUTING, Stage.RESUMING)) View.VISIBLE else View.GONE
        level.progress = 0
    }

    private fun idle(info: String = "Запустите MicLink на ПК в той же сети. Сканируйте код только со своего экрана.") {
        ticket = null
        show("Микрофон выключен", info, "Сканировать QR-код")
    }

    private val scanner = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@registerForActivityResult
        val pc = runCatching { Ticket.parse(raw) }.getOrNull()
            ?: return@registerForActivityResult idle("Нужен QR-код из окна MicLink на ПК.")
        ticket = pc
        render(Session.status)
    }

    private fun scan() {
        scanner.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Наведите камеру на QR-код MicLink")
                .setBeepEnabled(false)
                .setBarcodeImageEnabled(false)
        )
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            detail.text = "Разрешите доступ к микрофону в настройках приложения."
        } else if (ticket != null && Session.status.stage == Stage.IDLE) {
            // Do not start a microphone service behind a system dialog or while locked.
            detail.text = if (canNotify()) "Доступ разрешён. Нажмите кнопку для подключения."
                else "Уведомления выключены. Mute и остановка будут доступны в приложении."
        }
    }

    private fun canNotify(): Boolean {
        val manager = getSystemService(android.app.NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel("mic_session")?.importance != android.app.NotificationManager.IMPORTANCE_NONE
    }

    private fun requestAccess() {
        val pc = ticket ?: return
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && !requestedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestedNotifications = true
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissions.launch(needed.toTypedArray())
        } else {
            ticket = null
            Session.begin(this, pc)
        }
    }

    private fun command(action: String) {
        startService(Session.command(this, action))
    }

    override fun onStart() {
        super.onStart()
        Session.listener = ::render
        Session.level = { level.progress = it }
        render(Session.status)
    }

    override fun onStop() {
        Session.listener = null
        Session.level = null
        super.onStop()
    }

    private fun render(s: Status) {
        if (s.stage != Stage.IDLE) ticket = null
        when (s.stage) {
            Stage.IDLE -> {
                val pc = ticket
                when {
                    pc != null -> show("ПК ${pc.host.hostAddress}",
                        "Проверьте адрес. Запись продолжится при блокировке экрана. Разрешите уведомления для управления в фоне.",
                        "Включить микрофон")
                    s.message.isNotBlank() -> idle(s.message)
                    else -> idle()
                }
            }
            Stage.CONNECTING -> show("Подключение", "Проверяем сертификат ПК. Микрофон пока выключен.", "Отменить")
            Stage.LIVE -> show("В эфире",
                "Передаём звук на ${s.host}. " + if (canNotify()) "Экран можно погасить. Управление в уведомлении."
                    else "Уведомления выключены. Управление доступно здесь.", "Mute · выключить микрофон")
            Stage.MUTING -> show("Выключаем…", "Освобождаем микрофон.", "Выключение…")
            Stage.MUTED -> show("Микрофон выключен", "Mute · на ${s.host} идёт тишина. Соединение сохранено.", "Включить микрофон")
            Stage.RESUMING -> show("Включаем…", "Возобновляем запись.", "Включение…")
        }
    }
}
