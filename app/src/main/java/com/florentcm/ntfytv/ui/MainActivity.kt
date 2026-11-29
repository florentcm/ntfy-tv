package com.florentcm.ntfytv.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.florentcm.ntfytv.R
import com.florentcm.ntfytv.data.AuthType
import com.florentcm.ntfytv.data.ConfigStore
import com.florentcm.ntfytv.data.ConnectionState
import com.florentcm.ntfytv.data.NtfyMessage
import com.florentcm.ntfytv.data.OverlayPosition
import com.florentcm.ntfytv.data.OverlaySettings
import com.florentcm.ntfytv.data.RuntimeState
import com.florentcm.ntfytv.data.TopicStatus
import com.florentcm.ntfytv.data.TopicSubscription
import com.florentcm.ntfytv.service.NtfyService
import com.florentcm.ntfytv.util.NetworkUtils
import com.florentcm.ntfytv.web.WebConfigServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var configStore: ConfigStore
    private lateinit var webServer: WebConfigServer
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectJob: Job? = null

    private lateinit var tvServiceStatus: TextView
    private lateinit var tvOverlayStatus: TextView
    private lateinit var overlayWarningBanner: LinearLayout
    private lateinit var btnGrantOverlay: Button
    private lateinit var btnAddTopic: Button
    private lateinit var btnTestOverlay: Button
    private lateinit var btnOverlaySettings: Button
    private lateinit var btnToggleService: Button
    private lateinit var ivQrCode: ImageView
    private lateinit var tvWebUrl: TextView
    private lateinit var tvSettingsSummary: TextView
    private lateinit var topicsContainer: LinearLayout
    private lateinit var messagesContainer: LinearLayout

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        configStore = ConfigStore.getInstance(this)
        webServer = WebConfigServer(this)

        bindViews()
        setupListeners()
        requestPostNotificationsIfNeeded()

        // Auto-start service if user already has enabled topics
        if (!RuntimeState.serviceRunning.value && configStore.getSubscriptions().any { it.enabled }) {
            NtfyService.start(this)
        }

        btnAddTopic.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        webServer.start()
        refreshLanQr()
        refreshOverlayPermissionUi()
        startCollectingState()
    }

    override fun onResume() {
        super.onResume()
        refreshOverlayPermissionUi()
    }

    override fun onStop() {
        collectJob?.cancel()
        webServer.stop()
        super.onStop()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        overlayWarningBanner = findViewById(R.id.overlayWarningBanner)
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)
        btnAddTopic = findViewById(R.id.btnAddTopic)
        btnTestOverlay = findViewById(R.id.btnTestOverlay)
        btnOverlaySettings = findViewById(R.id.btnOverlaySettings)
        btnToggleService = findViewById(R.id.btnToggleService)
        ivQrCode = findViewById(R.id.ivQrCode)
        tvWebUrl = findViewById(R.id.tvWebUrl)
        tvSettingsSummary = findViewById(R.id.tvSettingsSummary)
        topicsContainer = findViewById(R.id.topicsContainer)
        messagesContainer = findViewById(R.id.messagesContainer)
    }

    private fun setupListeners() {
        btnGrantOverlay.setOnClickListener { openOverlayPermissionSettings() }
        btnAddTopic.setOnClickListener { showTopicDialog(null) }
        btnTestOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Grant Display over other apps permission first",
                    Toast.LENGTH_LONG
                ).show()
                openOverlayPermissionSettings()
            } else {
                NtfyService.sendTest(this, priority = 3)
            }
        }
        btnOverlaySettings.setOnClickListener { showSettingsDialog() }
        btnToggleService.setOnClickListener {
            if (RuntimeState.serviceRunning.value) {
                NtfyService.stop(this)
            } else {
                NtfyService.start(this)
            }
        }
    }

    private fun startCollectingState() {
        collectJob?.cancel()
        collectJob = uiScope.launch {
            launch {
                RuntimeState.serviceRunning.collect { running ->
                    tvServiceStatus.text = if (running) "Service: Running" else "Service: Stopped"
                    tvServiceStatus.setTextColor(
                        ContextCompat.getColor(
                            this@MainActivity,
                            if (running) R.color.status_ok else R.color.status_warn
                        )
                    )
                    btnToggleService.text = if (running) {
                        "Stop Background Service"
                    } else {
                        "Start Background Service"
                    }
                }
            }

            launch {
                combine(
                    configStore.subscriptions,
                    RuntimeState.topicStatuses
                ) { subs, statuses -> subs to statuses }
                    .collect { (subs, statuses) ->
                        renderSubscriptions(subs, statuses)
                    }
            }

            launch {
                configStore.settings.collect { settings ->
                    renderSettingsSummary(settings)
                }
            }

            launch {
                RuntimeState.recentMessages.collect { messages ->
                    renderMessages(messages)
                }
            }
        }
    }

    private fun refreshOverlayPermissionUi() {
        val granted = Settings.canDrawOverlays(this)
        tvOverlayStatus.text = if (granted) "Overlay: Ready" else "Overlay: Needed"
        tvOverlayStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (granted) R.color.status_ok else R.color.status_error
            )
        )
        overlayWarningBanner.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun refreshLanQr() {
        val ip = NetworkUtils.getLocalIpAddress()
        if (ip != null) {
            val url = "http://$ip:${WebConfigServer.DEFAULT_PORT}"
            tvWebUrl.text = url
            ivQrCode.setImageBitmap(NetworkUtils.generateQrCode(url, 320))
        } else {
            tvWebUrl.text = "No LAN network detected"
            ivQrCode.setImageBitmap(null)
        }
    }

    private fun renderSettingsSummary(settings: OverlaySettings) {
        val prioLabel = when (settings.minPriority) {
            1 -> "All priorities"
            2 -> "Low+"
            3 -> "Default+"
            4 -> "High+"
            else -> "Urgent only"
        }
        tvSettingsSummary.text = "${settings.position.label} • ${settings.durationSeconds}s • $prioLabel"
    }

    private fun renderSubscriptions(
        subs: List<TopicSubscription>,
        statuses: Map<String, TopicStatus>
    ) {
        topicsContainer.removeAllViews()
        if (subs.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No topics subscribed yet.\nSelect '+ Add Topic' or scan the QR code with your phone."
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                textSize = 14f
                setPadding(8, 12, 8, 12)
            }
            topicsContainer.addView(empty)
            return
        }

        val inflater = LayoutInflater.from(this)
        subs.forEach { sub ->
            val row = inflater.inflate(R.layout.item_subscription, topicsContainer, false)
            val statusDot = row.findViewById<View>(R.id.statusDot)
            val tvName = row.findViewById<TextView>(R.id.tvTopicName)
            val tvMeta = row.findViewById<TextView>(R.id.tvTopicMeta)
            val tvState = row.findViewById<TextView>(R.id.tvTopicState)

            tvName.text = sub.topic
            val authLabel = when (sub.authType) {
                AuthType.NONE -> "No auth"
                AuthType.BEARER -> "Token auth"
                AuthType.BASIC -> "Basic auth (${sub.username})"
            }
            tvMeta.text = "${sub.normalizedServerUrl()} • $authLabel"

            val status = statuses[sub.id]
            val (stateText, colorRes) = when {
                !sub.enabled -> "Disabled" to R.color.text_muted
                status == null -> "Idle" to R.color.text_muted
                status.state == ConnectionState.CONNECTED -> "Connected" to R.color.status_ok
                status.state == ConnectionState.CONNECTING -> "Connecting..." to R.color.status_warn
                status.state == ConnectionState.ERROR -> status.detail.ifBlank { "Error" } to R.color.status_error
                else -> "Stopped" to R.color.text_muted
            }
            val color = ContextCompat.getColor(this, colorRes)
            statusDot.setBackgroundColor(color)
            tvState.text = stateText
            tvState.setTextColor(color)

            row.setOnClickListener { showTopicDialog(sub) }
            topicsContainer.addView(row)
        }
    }

    private fun renderMessages(messages: List<NtfyMessage>) {
        messagesContainer.removeAllViews()
        if (messages.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Waiting for incoming ntfy notifications..."
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                textSize = 13f
                setPadding(8, 8, 8, 8)
            }
            messagesContainer.addView(empty)
            return
        }

        val inflater = LayoutInflater.from(this)
        messages.take(15).forEach { msg ->
            val row = inflater.inflate(R.layout.item_message, messagesContainer, false)
            val bar = row.findViewById<View>(R.id.msgPriorityBar)
            val tvTitle = row.findViewById<TextView>(R.id.tvMsgTitle)
            val tvMeta = row.findViewById<TextView>(R.id.tvMsgMeta)
            val tvBody = row.findViewById<TextView>(R.id.tvMsgBody)

            val prioColorRes = when (msg.priority) {
                5 -> R.color.priority_max
                4 -> R.color.priority_high
                3 -> R.color.priority_default
                2 -> R.color.priority_low
                else -> R.color.priority_min
            }
            bar.setBackgroundColor(ContextCompat.getColor(this, prioColorRes))
            tvTitle.text = msg.title.ifBlank { msg.topic }
            tvMeta.text = "${msg.topic} • P${msg.priority} • ${timeFormat.format(Date(msg.timeEpochSec * 1000L))}"
            tvBody.text = msg.message
            messagesContainer.addView(row)
        }
    }

    private fun showTopicDialog(existing: TopicSubscription?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_topic, null)
        val etServerUrl = view.findViewById<EditText>(R.id.etServerUrl)
        val etTopic = view.findViewById<EditText>(R.id.etTopic)
        val spAuthType = view.findViewById<Spinner>(R.id.spAuthType)
        val tokenGroup = view.findViewById<LinearLayout>(R.id.tokenGroup)
        val basicAuthGroup = view.findViewById<LinearLayout>(R.id.basicAuthGroup)
        val etToken = view.findViewById<EditText>(R.id.etToken)
        val etUsername = view.findViewById<EditText>(R.id.etUsername)
        val etPassword = view.findViewById<EditText>(R.id.etPassword)
        val cbEnabled = view.findViewById<CheckBox>(R.id.cbEnabled)

        val authLabels = listOf("None (Public Topic)", "Access Token (Bearer)", "Username & Password (Basic)")
        spAuthType.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, authLabels)

        spAuthType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                tokenGroup.visibility = if (position == 1) View.VISIBLE else View.GONE
                basicAuthGroup.visibility = if (position == 2) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        if (existing != null) {
            etServerUrl.setText(existing.serverUrl)
            etTopic.setText(existing.topic)
            spAuthType.setSelection(existing.authType.ordinal)
            etToken.setText(existing.token)
            etUsername.setText(existing.username)
            etPassword.setText(existing.password)
            cbEnabled.isChecked = existing.enabled
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add ntfy Topic" else "Edit Topic")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val topic = etTopic.text.toString().trim()
                if (topic.isEmpty()) {
                    Toast.makeText(this, "Topic name cannot be empty", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val authType = AuthType.values()[spAuthType.selectedItemPosition]
                val updated = TopicSubscription(
                    id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                    serverUrl = etServerUrl.text.toString().trim().ifBlank { TopicSubscription.DEFAULT_SERVER_URL },
                    topic = topic,
                    authType = authType,
                    token = etToken.text.toString().trim(),
                    username = etUsername.text.toString().trim(),
                    password = etPassword.text.toString(),
                    enabled = cbEnabled.isChecked
                )
                configStore.upsertSubscription(updated)
                if (RuntimeState.serviceRunning.value) {
                    NtfyService.reload(this)
                } else if (updated.enabled) {
                    NtfyService.start(this)
                }
            }
            .setNegativeButton("Cancel", null)

        if (existing != null) {
            builder.setNeutralButton("Delete") { _, _ ->
                configStore.deleteSubscription(existing.id)
                if (RuntimeState.serviceRunning.value) {
                    NtfyService.reload(this)
                }
            }
        }

        builder.show()
    }

    private fun showSettingsDialog() {
        val current = configStore.getSettings()
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)

        val spPosition = view.findViewById<Spinner>(R.id.spPosition)
        val spDuration = view.findViewById<Spinner>(R.id.spDuration)
        val spMinPriority = view.findViewById<Spinner>(R.id.spMinPriority)
        val cbAutoStart = view.findViewById<CheckBox>(R.id.cbAutoStart)

        val positions = OverlayPosition.values()
        spPosition.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            positions.map { it.label }
        )
        spPosition.setSelection(positions.indexOf(current.position).coerceAtLeast(0))

        val durations = listOf(4, 6, 8, 12, 15, 20)
        spDuration.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            durations.map { "$it seconds" }
        )
        spDuration.setSelection(durations.indexOf(current.durationSeconds).let { if (it >= 0) it else 2 })

        val priorities = listOf(
            "1 - Min (Show All)",
            "2 - Low+",
            "3 - Default+",
            "4 - High+",
            "5 - Urgent Only"
        )
        spMinPriority.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, priorities)
        spMinPriority.setSelection((current.minPriority - 1).coerceIn(0, 4))

        cbAutoStart.isChecked = current.autoStartOnBoot

        AlertDialog.Builder(this)
            .setTitle("Overlay Settings")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val newSettings = OverlaySettings(
                    position = positions[spPosition.selectedItemPosition],
                    durationSeconds = durations[spDuration.selectedItemPosition],
                    minPriority = spMinPriority.selectedItemPosition + 1,
                    maxVisible = current.maxVisible,
                    autoStartOnBoot = cbAutoStart.isChecked
                )
                configStore.updateSettings(newSettings)
                Toast.makeText(this, "Settings updated", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Your TV hides this setting. Grant via ADB: adb shell appops set $packageName SYSTEM_ALERT_WINDOW allow",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun requestPostNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }
    }
}
