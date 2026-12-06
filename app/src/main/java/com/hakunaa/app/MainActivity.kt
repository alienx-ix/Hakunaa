package com.hakunaa.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.hakunaa.app.image.ImageCompressActivity
import com.hakunaa.app.pdf.PdfToolsActivity
import com.hakunaa.app.scanner.ScannerActivity
import com.hakunaa.app.video.VideoToolsActivity
import com.hakunaa.app.whatsapp.WhatsAppOptimizeActivity
import com.hakunaa.app.core.CacheManager
import com.hakunaa.app.core.StatusBar
import com.hakunaa.app.files.FilesActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Status bar (v0.1.97): keep it visible, no overlap.
        StatusBar.setup(this, true)
        // Show the installed version on the home screen, so a test
        // result can always be tied to the exact build that ran.
        try {
            val info = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView>(R.id.tvVersion).text = "Hakunaa v${info.versionName}"
        } catch (_: Throwable) {
        }

        findViewById<View>(R.id.cardPdf).setOnClickListener {
            startActivity(Intent(this, PdfToolsActivity::class.java))
        }
        findViewById<View>(R.id.cardImage).setOnClickListener {
            startActivity(Intent(this, ImageCompressActivity::class.java))
        }
        findViewById<View>(R.id.cardVideo).setOnClickListener {
            startActivity(Intent(this, VideoToolsActivity::class.java))
        }
        findViewById<View>(R.id.cardScanner).setOnClickListener {
            startActivity(Intent(this, ScannerActivity::class.java))
        }
        findViewById<View>(R.id.cardWhatsApp).setOnClickListener {
            startActivity(Intent(this, WhatsAppOptimizeActivity::class.java))
        }
        findViewById<View>(R.id.cardFiles).setOnClickListener {
            startActivity(Intent(this, FilesActivity::class.java))
        }
        // v0.1.249: cache cycle — delete expired cache files on app
        // start, so unwanted cache never piles up and everything
        // stays smooth. (App closed? No code runs while fully closed,
        // so the delete happens on the next launch — the user never
        // sees expired files and the storage is reclaimed then.)
        // 2026-12-06 (W-M6): cleanExpired walks the whole cache dir
        // with a canonicalPath lookup per file — disk I/O that used
        // to run on the main thread at every cold start. Off-thread
        // now (FilesActivity.refreshCacheTab already does the same).
        Thread {
            try {
                CacheManager.cleanExpired(this)
            } catch (_: Throwable) {
            }
        }.start()
    }
}
