package com.example.questlauncher

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

data class GameEntry(
    val id: String,
    val name: String,
    val pkg: String,
    val version: String,
    val category: String,
    val apkUrl: String,
    val notes: String
)

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("quest_launcher_prefs", Context.MODE_PRIVATE) }
    private val defaultUrl =
        "https://raw.githubusercontent.com/betweenbrothersmd-netizen/launcher-for-vr/main/games.json"

    private val handler = Handler(Looper.getMainLooper())
    private var activeDownloadId: Long = -1L
    private var activeProgressBar: ProgressBar? = null
    private var activeStatusLabel: TextView? = null

    private lateinit var listContainer: LinearLayout
    private lateinit var statusText: TextView
    private var allGames: List<GameEntry> = emptyList()
    private var filterMode = "ALL" // ALL, INSTALLED, AVAILABLE
    private var searchQuery = ""

    private val progressPoll = object : Runnable {
        override fun run() {
            if (activeDownloadId == -1L) return
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val q = DownloadManager.Query().setFilterById(activeDownloadId)
            dm.query(q)?.use { c ->
                if (c.moveToFirst()) {
                    val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    if (total > 0) {
                        val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                        activeProgressBar?.progress = pct
                        activeStatusLabel?.text = "Descărcare: $pct%"
                    }
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            val id = activeDownloadId
                            stopDownloadTracking("Gata de instalare")
                            installDownloadedApk(id)
                            return
                        }
                        DownloadManager.STATUS_FAILED -> {
                            stopDownloadTracking("Descărcare eșuată")
                            return
                        }
                    }
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#090D16"))
            setPadding(32, 28, 32, 28)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "NETIZEN QUEST LAUNCHER"
            setTextColor(Color.WHITE)
            textSize = 24f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        topBar.addView(title)
        topBar.addView(makeBtn("Reîncarcă", "#2563EB") { fetchCatalog() })
        topBar.addView(makeGap(10))
        topBar.addView(makeBtn("Setări", "#334155") { openSettingsDialog() })

        val searchBox = EditText(this).apply {
            hint = "Caută joc sau categorie..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 15f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111827"))
                cornerRadius = 16f
                setStroke(2, Color.parseColor("#1E293B"))
            }
            setPadding(20, 14, 20, 14)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    renderList()
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            })
        }

        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        }
        filterRow.addView(makeBtn("Toate", "#1E293B") { filterMode = "ALL"; renderList() })
        filterRow.addView(makeGap(10))
        filterRow.addView(makeBtn("Instalată", "#14532D") { filterMode = "INSTALLED"; renderList() })
        filterRow.addView(makeGap(10))
        filterRow.addView(makeBtn("Disponibile", "#0C4A6E") { filterMode = "AVAILABLE"; renderList() })
        filterRow.addView(makeGap(10))
        filterRow.addView(makeBtn("Anulează DL", "#7F1D1D") { cancelActiveDownload() })

        statusText = TextView(this).apply {
            text = "Se încarcă..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(0, 12, 0, 12)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listContainer)

        root.addView(topBar)
        root.addView(searchBox)
        root.addView(filterRow)
        root.addView(statusText)
        root.addView(scroll)
        setContentView(root)

        fetchCatalog()
    }

    private fun currentJsonUrl(): String =
        prefs.getString("games_json_url", defaultUrl) ?: defaultUrl

    private fun openSettingsDialog() {
        val input = EditText(this).apply {
            setText(currentJsonUrl())
            setTextColor(Color.BLACK)
        }
        AlertDialog.Builder(this)
            .setTitle("Setări Launcher")
            .setMessage("URL games.json:")
            .setView(input)
            .setPositiveButton("Salvează") { _, _ ->
                prefs.edit().putString("games_json_url", input.text.toString().trim()).apply()
                fetchCatalog()
            }
            .setNeutralButton("Reset") { _, _ ->
                prefs.edit().putString("games_json_url", defaultUrl).apply()
                fetchCatalog()
            }
            .setNegativeButton("Închide", null)
            .show()
    }

    private fun fetchCatalog() {
        val url = currentJsonUrl()
        statusText.text = "Sincronizare catalog..."
        thread {
            val raw = try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            } catch (_: Exception) {
                loadAssetFallback()
            }

            if (raw == null) {
                runOnUiThread { statusText.text = "Eroare la citirea catalogului ($url)" }
                return@thread
            }

            try {
                val arr = JSONArray(raw)
                val list = mutableListOf<GameEntry>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(
                        GameEntry(
                            id = o.optString("id", "game_$i"),
                            name = o.optString("name", "Joc"),
                            pkg = o.optString("package", ""),
                            version = o.optString("version", "1.0"),
                            category = o.optString("category", "VR"),
                            apkUrl = o.optString("apkUrl", ""),
                            notes = o.optString("notes", "")
                        )
                    )
                }
                runOnUiThread {
                    allGames = list
                    statusText.text = "Catalog: ${list.size} jocuri"
                    renderList()
                }
            } catch (_: Exception) {
                runOnUiThread { statusText.text = "JSON invalid în catalog" }
            }
        }
    }

    private fun loadAssetFallback(): String? = try {
        assets.open("games_fallback.json").bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        null
    }

    private fun renderList() {
        listContainer.removeAllViews()
        val q = searchQuery.lowercase()
        val filtered = allGames.filter { g ->
            val installed = isInstalled(g.pkg)
            val matchesFilter = when (filterMode) {
                "INSTALLED" -> installed
                "AVAILABLE" -> !installed
                else -> true
            }
            val matchesSearch = q.isEmpty() ||
                g.name.lowercase().contains(q) ||
                g.pkg.lowercase().contains(q) ||
                g.category.lowercase().contains(q)
            matchesFilter && matchesSearch
        }

        for (game in filtered) {
            val installed = isInstalled(game.pkg)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 20, 24, 20)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#11192C"))
                    cornerRadius = 22f
                    setStroke(2, Color.parseColor(if (installed) "#22C55E" else "#2563EB"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 16 }
            }

            val rowTop = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val nameTv = TextView(this).apply {
                text = game.name
                setTextColor(Color.WHITE)
                textSize = 20f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val badgeTv = TextView(this).apply {
                text = if (installed) "INSTALAT" else game.category.uppercase()
                setTextColor(Color.parseColor(if (installed) "#4ADE80" else "#38BDF8"))
                textSize = 12f
            }
            rowTop.addView(nameTv)
            rowTop.addView(badgeTv)

            val metaTv = TextView(this).apply {
                text = "${game.pkg} • v${game.version}"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 13f
                setPadding(0, 4, 0, 10)
            }

            val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
                visibility = LinearLayout.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    14
                ).apply { bottomMargin = 10 }
            }

            val rowBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (installed) {
                rowBtns.addView(makeBtn("Pornește", "#16A34A") { launchPackage(game.pkg) })
                rowBtns.addView(makeGap(10))
                rowBtns.addView(makeBtn("Dezinstalează", "#991B1B") { uninstallPackage(game.pkg) })
            } else {
                rowBtns.addView(makeBtn("Descarcă & Instalează", "#0284C7") {
                    startDownload(game, progress)
                })
            }
            rowBtns.addView(makeGap(10))
            rowBtns.addView(makeBtn("Info", "#1E293B") {
                AlertDialog.Builder(this)
                    .setTitle(game.name)
                    .setMessage("ID: ${game.id}\nPackage: ${game.pkg}\nVersiune: ${game.version}\nNote: ${game.notes}\nURL: ${game.apkUrl}")
                    .setPositiveButton("OK", null)
                    .show()
            })

            card.addView(rowTop)
            card.addView(metaTv)
            card.addView(progress)
            card.addView(rowBtns)
            listContainer.addView(card)
        }
    }

    private fun startDownload(game: GameEntry, bar: ProgressBar) {
        if (game.apkUrl.isBlank()) {
            Toast.makeText(this, "Lipsește apkUrl", Toast.LENGTH_SHORT).show()
            return
        }
        cancelActiveDownload()
        val fileName = "${game.id}_${game.version}.apk"
        val req = DownloadManager.Request(Uri.parse(game.apkUrl))
            .setTitle(game.name)
            .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, fileName)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        activeDownloadId = dm.enqueue(req)
        activeProgressBar = bar
        activeStatusLabel = statusText
        bar.visibility = LinearLayout.VISIBLE
        bar.progress = 0
        statusText.text = "Descărcare: 0%"
        handler.post(progressPoll)
    }

    private fun cancelActiveDownload() {
        if (activeDownloadId != -1L) {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.remove(activeDownloadId)
        }
        stopDownloadTracking("Descărcare oprită")
    }

    private fun stopDownloadTracking(msg: String) {
        handler.removeCallbacks(progressPoll)
        activeDownloadId = -1L
        activeProgressBar?.visibility = LinearLayout.GONE
        activeProgressBar = null
        activeStatusLabel = null
        statusText.text = msg
    }

    private fun installDownloadedApk(downloadId: Long) {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val uri = dm.getUriForDownloadedFile(downloadId) ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun isInstalled(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return try {
            packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun launchPackage(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        if (i != null) startActivity(i)
        else Toast.makeText(this, "Nu pot lansa $pkg", Toast.LENGTH_SHORT).show()
    }

    private fun uninstallPackage(pkg: String) {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
        startActivity(intent)
    }

    private fun makeBtn(label: String, hex: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 13f
        isAllCaps = false
        background = GradientDrawable().apply {
            setColor(Color.parseColor(hex))
            cornerRadius = 14f
        }
        setPadding(20, 10, 20, 10)
        setOnClickListener { action() }
    }

    private fun makeGap(dp: Int): TextView = TextView(this).apply { width = dp * 2 }

    override fun onResume() {
        super.onResume()
        if (allGames.isNotEmpty()) renderList()
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressPoll)
        super.onDestroy()
    }
}
