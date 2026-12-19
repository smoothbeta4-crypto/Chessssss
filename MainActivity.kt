// MainActivity.kt
package com.matcha.chessoverlay

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "chess_overlay_prefs"
        const val PREF_ENDPOINT = "endpoint"
    }

    private lateinit var tvStatus: TextView
    private lateinit var etEndpoint: EditText

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Whatever the answer, just refresh the status text; notifications
            // are a nice-to-have for the foreground service, not a hard block.
            refreshStatus()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        etEndpoint = findViewById(R.id.etEndpoint)

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        etEndpoint.setText(
            prefs.getString(PREF_ENDPOINT, getString(R.string.endpoint_default))
        )

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener { onStartClicked() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { onStopClicked() }

        maybeRequestNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun onStartClicked() {
        val endpoint = etEndpoint.text?.toString()?.trim().orEmpty()
        if (endpoint.isEmpty() || (!endpoint.startsWith("http://") && !endpoint.startsWith("https://"))) {
            tvStatus.text = "Alamat endpoint tidak valid. Contoh: http://192.168.1.5:8080/uci"
            return
        }
        if (!isAccessibilityServiceEnabled()) {
            tvStatus.text = getString(R.string.status_accessibility_off)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            tvStatus.text = getString(R.string.status_overlay_perm_off)
            return
        }

        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .putString(PREF_ENDPOINT, endpoint)
            .apply()

        val intent = Intent(this, OverlayService::class.java).apply {
            putExtra(OverlayService.EXTRA_ENDPOINT, endpoint)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        tvStatus.text = getString(R.string.status_service_running)
    }

    private fun onStopClicked() {
        stopService(Intent(this, OverlayService::class.java))
        tvStatus.text = getString(R.string.status_service_stopped)
    }

    private fun refreshStatus() {
        tvStatus.text = when {
            !isAccessibilityServiceEnabled() -> getString(R.string.status_accessibility_off)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this) ->
                getString(R.string.status_overlay_perm_off)
            else -> getString(R.string.status_ready)
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    /** Checks the system's enabled-accessibility-services list for our own service. */
    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponent = ComponentName(this, ChessAccessibilityService::class.java)
        val enabledServicesSetting = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val colonSplitter = TextUtils.SimpleStringSplitter(':')
        colonSplitter.setString(enabledServicesSetting)
        while (colonSplitter.hasNext()) {
            val componentName = ComponentName.unflattenFromString(colonSplitter.next())
            if (componentName != null && componentName == expectedComponent) return true
        }
        return false
    }
}
