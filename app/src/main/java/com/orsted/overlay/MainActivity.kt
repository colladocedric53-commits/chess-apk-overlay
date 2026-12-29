package com.orsted.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    companion object {
        private const val REQ_OVERLAY = 1001
        private const val REQ_CAPTURE = 1002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0C1C14"))
            setPadding(48, 48, 48, 48)
        }
        val title = TextView(this).apply {
            text = "ORSTED CHESS OVERLAY"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#2ECC71"))
            gravity = Gravity.CENTER
        }
        val sub = TextView(this).apply {
            text = "Standalone arm64 Overlay • Icy Sea + Classic\n\n1. Tap Start Overlay & grant screen capture.\n2. Open Chess.com (Icy Sea + Classic).\n3. On a starting board, tap Calibrate once."
            textSize = 13f
            setTextColor(Color.parseColor("#EEFAF3"))
            gravity = Gravity.CENTER
            setPadding(0, 28, 0, 42)
        }
        val startBtn = Button(this).apply {
            text = "Start Floating Overlay"
            setBackgroundColor(Color.parseColor("#2ECC71"))
            setTextColor(Color.parseColor("#04130A"))
            setOnClickListener { beginStartFlow() }
        }
        root.addView(title)
        root.addView(sub)
        root.addView(startBtn)
        setContentView(root)
    }

    private fun beginStartFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Enable 'Display over other apps' for Orsted Overlay", Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY)
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OVERLAY) {
            if (Settings.canDrawOverlays(this)) beginStartFlow()
        } else if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                val svc = Intent(this, OverlayService::class.java).apply {
                    putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(OverlayService.EXTRA_RESULT_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
                moveTaskToBack(true)
            } else {
                Toast.makeText(this, "Screen capture permission is required to read the board.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
