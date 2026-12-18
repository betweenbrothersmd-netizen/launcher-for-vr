package com.example.questlauncher

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.net.URL

class MainActivity : AppCompatActivity() {

    private val gamesJsonUrl =
        "https://raw.githubusercontent.com/betweenbrothersmd-netizen/launcher-for-vr/main/games.json"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        scroll.addView(layout)
        setContentView(scroll)

        val status = TextView(this).apply { text = "Se încarcă games.json..." }
        layout.addView(status)

        Thread {
            try {
                val raw = URL(gamesJsonUrl).readText()
                val arr = JSONArray(raw)
                runOnUiThread {
                    layout.removeAllViews()
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val title = obj.optString("title", "Joc")
                        val apkUrl = obj.optString("apkUrl", "")
                        val pkg = obj.optString("packageName", "")

                        val btn = Button(this).apply {
                            text = if (pkg.isNotBlank()) "$title ($pkg)" else title
                            setOnClickListener {
                                if (apkUrl.startsWith("http")) {
                                    downloadApk(title, apkUrl)
                                }
                            }
                        }
                        layout.addView(btn)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Eroare: ${e.message}" }
            }
        }.start()
    }

    private fun downloadApk(title: String, url: String) {
        val fileName = "${title.replace("\\s+".toRegex(), "_")}.apk"
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.enqueue(request)

        val file = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
        if (file.exists()) {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
    }
}
