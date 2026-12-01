package com.example.textureoverlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var detailButton: Button

    private val modelFile: File
        get() = File(filesDir, "model.onnx")

    private val reqCapture = 1001
    private val reqPick = 1002
    private val reqNotif = 1003

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Texture Overlay"
            textSize = 22f
        })
        status = TextView(this).apply {
            textSize = 15f
            setPadding(0, pad, 0, pad)
        }
        root.addView(status)
        root.addView(button("Скачать модель") { downloadModel() })
        root.addView(button("Выбрать файл модели (.onnx)") { pickModel() })
        detailButton = button("") { cycleDetail() }
        root.addView(detailButton)
        root.addView(button("Запустить") { start() })
        root.addView(button("Остановить") {
            stopService(Intent(this, OverlayService::class.java))
            setStatus("Остановлено.")
        })
        setContentView(ScrollView(this).apply { addView(root) })
        updateDetailText()
        refreshStatus()
    }

    private fun button(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
    }

    private fun setStatus(text: String) {
        runOnUiThread { status.text = text }
    }

    private fun refreshStatus() {
        if (modelFile.exists()) {
            setStatus("Модель на месте (${modelFile.length() / 1048576} МБ). Можно запускать.")
        } else {
            setStatus("Модели нет. Нажмите «Скачать модель» (нужен интернет).")
        }
    }

    private fun updateDetailText() {
        detailButton.text = "Детальность: ${Shared.DETAIL_NAMES[Shared.detail]}"
    }

    private fun cycleDetail() {
        Shared.detail = (Shared.detail + 1) % Shared.DETAIL_NAMES.size
        updateDetailText()
    }

    private fun downloadModel() {
        setStatus("Подключаюсь...")
        Thread {
            var error = ""
            for (url in Shared.MODEL_URLS) {
                try {
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    if (conn.responseCode != 200) {
                        error = "HTTP ${conn.responseCode}"
                        continue
                    }
                    val total = conn.contentLength
                    val tmp = File(filesDir, "model.tmp")
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastUi = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi > 300) {
                                    lastUi = now
                                    val totalText = if (total > 0) (total / 1048576).toString() else "?"
                                    setStatus("Скачиваю: ${done / 1048576} из $totalText МБ")
                                }
                            }
                        }
                    }
                    if (tmp.length() < 1_000_000) {
                        error = "файл слишком маленький"
                        tmp.delete()
                        continue
                    }
                    modelFile.delete()
                    tmp.renameTo(modelFile)
                    refreshStatus()
                    return@Thread
                } catch (t: Throwable) {
                    error = t.message ?: t.toString()
                }
            }
            setStatus("Не удалось скачать модель ($error). Скачайте файл model.onnx вручную и выберите его кнопкой ниже.")
        }.start()
    }

    private fun pickModel() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, reqPick)
    }

    private fun start() {
        if (!modelFile.exists()) {
            setStatus("Сначала скачайте модель или выберите файл.")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            setStatus("Разрешите показ поверх других приложений и нажмите «Запустить» ещё раз.")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), reqNotif)
            return
        }
        launchCapture()
    }

    private fun launchCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqNotif) launchCapture()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            reqCapture -> {
                if (resultCode == RESULT_OK && data != null) {
                    val intent = Intent(this, OverlayService::class.java)
                        .putExtra(Shared.EXTRA_CODE, resultCode)
                        .putExtra(Shared.EXTRA_DATA, data)
                    startForegroundService(intent)
                    setStatus("Работает. Откройте игру. Остановить можно кнопкой или через уведомление.")
                    moveTaskToBack(true)
                } else {
                    setStatus("Доступ к захвату экрана не дан.")
                }
            }
            reqPick -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) copyModel(uri)
            }
        }
    }

    private fun copyModel(uri: Uri) {
        setStatus("Копирую модель...")
        Thread {
            try {
                contentResolver.openInputStream(uri)!!.use { input ->
                    modelFile.outputStream().use { output -> input.copyTo(output) }
                }
                refreshStatus()
            } catch (t: Throwable) {
                setStatus("Не удалось скопировать файл: ${t.message}")
            }
        }.start()
    }
}
