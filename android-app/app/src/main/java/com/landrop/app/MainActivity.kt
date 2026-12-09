package com.landrop.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private var service: ShareServerService? = null
    private var bound = false
    private var selectedUri: Uri? = null

    private lateinit var txtFileName: TextView
    private lateinit var txtFileSize: TextView
    private lateinit var btnPickFile: Button
    private lateinit var chkDirectOpen: CheckBox
    private lateinit var btnToggleShare: Button
    private lateinit var txtUrl: TextView
    private lateinit var btnCopyUrl: Button
    private lateinit var imgQr: ImageView
    private lateinit var txtLog: TextView

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            onFileSelected(uri)
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as ShareServerService.LocalBinder).getService()
            bound = true
            service?.setLogListener { msg ->
                runOnUiThread {
                    txtLog.text = "$msg\n${txtLog.text}".take(1200)
                }
            }
            refreshUi()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        txtFileName = findViewById(R.id.txtFileName)
        txtFileSize = findViewById(R.id.txtFileSize)
        btnPickFile = findViewById(R.id.btnPickFile)
        chkDirectOpen = findViewById(R.id.chkDirectOpen)
        btnToggleShare = findViewById(R.id.btnToggleShare)
        txtUrl = findViewById(R.id.txtUrl)
        btnCopyUrl = findViewById(R.id.btnCopyUrl)
        imgQr = findViewById(R.id.imgQr)
        txtLog = findViewById(R.id.txtLog)

        val svcIntent = Intent(this, ShareServerService::class.java)
        startService(svcIntent)
        bindService(svcIntent, conn, Context.BIND_AUTO_CREATE)

        btnPickFile.setOnClickListener {
            picker.launch(arrayOf("*/*"))
        }

        chkDirectOpen.setOnCheckedChangeListener { _, isChecked ->
            service?.server?.directOpenMode = isChecked
        }

        btnToggleShare.setOnClickListener {
            val svc = service ?: return@setOnClickListener
            if (svc.server.isRunning) {
                svc.stopSharing()
                refreshUi()
            } else {
                startSharingNow()
            }
        }

        btnCopyUrl.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("LanDrop URL", txtUrl.text.toString()))
            Toast.makeText(this, "تم نسخ الرابط", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onFileSelected(uri: Uri) {
        selectedUri = uri
        val svc = service
        if (svc != null) {
            val meta = svc.server.queryFileMeta(uri)
            txtFileName.text = meta.name
            txtFileSize.text = if (meta.size >= 0) "${meta.size} bytes" else "جاهز للمشاركة"
            if (!svc.server.isRunning) {
                startSharingNow()
            } else {
                svc.server.sharedUri = uri
            }
        }
    }

    private fun startSharingNow() {
        val uri = selectedUri
        val svc = service ?: return
        if (uri == null) {
            Toast.makeText(this, "اختر ملفاً أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, ShareServerService::class.java))
        val url = svc.startSharing(uri, chkDirectOpen.isChecked)
        txtUrl.text = url
        imgQr.setImageBitmap(QrEncoder.renderQr(url, 360))
        refreshUi()
    }

    private fun refreshUi() {
        val running = service?.server?.isRunning == true
        if (running) {
            val url = "http://${NetworkUtils.getLocalWifiIp()}:${service?.server?.port ?: 8765}"
            txtUrl.text = url
            imgQr.setImageBitmap(QrEncoder.renderQr(url, 360))
            btnToggleShare.text = getString(R.string.share_stop)
            btnToggleShare.setBackgroundColor(Color.rgb(239, 68, 68))
            btnToggleShare.setTextColor(Color.WHITE)
        } else {
            val ip = NetworkUtils.getLocalWifiIp()
            val url = "http://$ip:8765"
            txtUrl.text = url
            imgQr.setImageBitmap(QrEncoder.renderQr(url, 360))
            btnToggleShare.text = getString(R.string.share_start)
            btnToggleShare.setBackgroundColor(Color.rgb(16, 185, 129))
            btnToggleShare.setTextColor(Color.rgb(5, 46, 22))
        }
    }

    override fun onDestroy() {
        if (bound) {
            unbindService(conn)
            bound = false
        }
        super.onDestroy()
    }
}
