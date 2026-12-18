package com.example.questlauncher

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

data class LauncherGame(
    val id: String,
    val name: String,
    val pkg: String,
    val version: String,
    val category: String,
    val sizeMb: Int,
    val featured: Boolean,
    val coverUrl: String,
    val apkUrl: String,
    val notes: String
)

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("quest_launcher_prefs", Context.MODE_PRIVATE) }
    private val defaultJsonUrl =
        "https://raw.githubusercontent.com/betweenbrothersmd-netizen/launcher-for-vr/main/games.json"

    private val coverCache = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024) / 8).toInt().coerceAtLeast(1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeDownloadId: Long = -1L
    private var activeProgressBar: ProgressBar? = null

    private lateinit var contentContainer: LinearLayout
    private lateinit var statusText: TextView

    private var allGames: List<LauncherGame> = emptyList()
    private var activeTab = "CATALOG" // CATALOG, DOWNLOADS, SETTINGS
    private var filterMode = "ALL" // ALL, INSTALLED, UPDATES, AVAILABLE
    private var searchQuery = ""

    private val downloadPoller = object : Runnable {
        override fun run() {
            if (activeDownloadId == -1L) return
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.query(DownloadManager.Query().setFilterById(activeDownloadId))?.use { c ->
                if (c.moveToFirst()) {
                    val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    if (total > 0) {
                        val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                        activeProgressBar?.progress = pct
                        statusText.text = "Descărcare APK: $pct%"
                    }
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            val finishedId = activeDownloadId
                            stopPoller("Descărcare finalizată — pornesc instalarea")
                            installFromDownloadManager(finishedId)
                            return
                        }
                        DownloadManager.STATUS_FAILED -> {
                            stopPoller("Descărcare eșuată")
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
            setBackgroundColor(Color.parseColor("#070B14"))
            setPadding(30, 26, 30, 26)
        }

        // Top navigation bar
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val brand = TextView(this).apply {
            text = "QUEST LAUNCHER PRO"
            setTextColor(Color.WHITE)
            textSize = 24f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        navRow.addView(brand)
        navRow.addView(makeButton("Catalog", "#2563EB") { activeTab = "CATALOG"; renderActiveTab() })
        navRow.addView(makeGap(8))
        navRow.addView(makeButton("Descărcări", "#1E293B") { activeTab = "DOWNLOADS"; renderActiveTab() })
        navRow.addView(makeGap(8))
        navRow.addView(makeButton("Setări", "#334155") { activeTab = "SETTINGS"; renderActiveTab() })
        navRow.addView(makeGap(8))
        navRow.addView(makeButton("Sync", "#0F766E") { syncCatalog() })

        statusText = TextView(this).apply {
            text = "Inițializare..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setPadding(0, 12, 0, 10)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        contentContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(contentContainer)

        root.addView(navRow)
        root.addView(statusText)
        root.addView(scroll)
        setContentView(root)

        syncCatalog()
    }

    private fun currentJsonUrl(): String =
        prefs.getString("games_json_url", defaultJsonUrl) ?: defaultJsonUrl

    private fun syncCatalog() {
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
                loadFallbackJson()
            }

            if (raw == null) {
                runOnUiThread { statusText.text = "Nu pot citi catalogul ($url)" }
                return@thread
            }

            try {
                val arr = JSONArray(raw)
                val parsed = mutableListOf<LauncherGame>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    parsed.add(
                        LauncherGame(
                            id = o.optString("id", "game_$i"),
                            name = o.optString("name", "Joc VR"),
                            pkg = o.optString("package", ""),
                            version = o.optString("version", "1.0"),
                            category = o.optString("category", "VR"),
                            sizeMb = o.optInt("sizeMb", 0),
                            featured = o.optBoolean("featured", i == 0),
                            coverUrl = o.optString("coverUrl", ""),
                            apkUrl = o.optString("apkUrl", ""),
                            notes = o.optString("notes", "")
                        )
                    )
                }
                prefs.edit().putString("cached_games_json", raw).apply()
                runOnUiThread {
                    allGames = parsed
                    statusText.text = "Catalog sincronizat: ${parsed.size} titluri"
                    renderActiveTab()
                }
            } catch (_: Exception) {
                runOnUiThread { statusText.text = "Eroare de parsare JSON" }
            }
        }
    }

    private fun loadFallbackJson(): String? {
        prefs.getString("cached_games_json", null)?.let { return it }
        return try {
            assets.open("games_fallback.json").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun renderActiveTab() {
        contentContainer.removeAllViews()
        when (activeTab) {
            "DOWNLOADS" -> renderDownloadsTab()
            "SETTINGS" -> renderSettingsTab()
            else -> renderCatalogTab()
        }
    }

    private fun renderCatalogTab() {
        // Search box
        val search = EditText(this).apply {
            setText(searchQuery)
            hint = "Caută titlu, pachet sau categorie..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 15f
            background = makeCardDrawable("#111827", "#1E293B", 16f)
            setPadding(20, 14, 20, 14)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    renderActiveTab()
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            })
        }
        contentContainer.addView(search)

        // Filter row
        val filters = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12; bottomMargin = 14 }
        }
        filters.addView(makeButton("Toate", if (filterMode == "ALL") "#2563EB" else "#1E293B") {
            filterMode = "ALL"; renderActiveTab()
        })
        filters.addView(makeGap(8))
        filters.addView(makeButton("Instalată", if (filterMode == "INSTALLED") "#16A34A" else "#1E293B") {
            filterMode = "INSTALLED"; renderActiveTab()
        })
        filters.addView(makeGap(8))
        filters.addView(makeButton("Actualizări", if (filterMode == "UPDATES") "#D97706" else "#1E293B") {
            filterMode = "UPDATES"; renderActiveTab()
        })
        filters.addView(makeGap(8))
        filters.addView(makeButton("Disponibile", if (filterMode == "AVAILABLE") "#0284C7" else "#1E293B") {
            filterMode = "AVAILABLE"; renderActiveTab()
        })
        contentContainer.addView(filters)

        // Hero card
        allGames.firstOrNull { it.featured }?.let { hero ->
            contentContainer.addView(buildHeroCard(hero))
        }

        val q = searchQuery.lowercase()
        val filtered = allGames.filter { g ->
            val installedVer = installedVersionName(g.pkg)
            val isInstalled = installedVer != null
            val hasUpdate = installedVer != null && installedVer != g.version

            val matchesFilter = when (filterMode) {
                "INSTALLED" -> isInstalled
                "UPDATES" -> hasUpdate
                "AVAILABLE" -> !isInstalled
                else -> true
            }
            val matchesQuery = q.isEmpty() ||
                g.name.lowercase().contains(q) ||
                g.pkg.lowercase().contains(q) ||
                g.category.lowercase().contains(q)
            matchesFilter && matchesQuery
        }

        for (game in filtered) {
            contentContainer.addView(buildGameCard(game))
        }
    }

    private fun buildHeroCard(game: LauncherGame): LinearLayout {
        val installedVer = installedVersionName(game.pkg)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(26, 22, 26, 22)
            background = makeCardDrawable("#131D33", "#38BDF8", 24f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 18 }
        }

        val banner = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 170).apply {
                bottomMargin = 14
            }
        }
        loadCoverAsync(game.id, game.coverUrl, banner)

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "FEATURED • ${game.name}"
            setTextColor(Color.WHITE)
            textSize = 22f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val verTv = TextView(this).apply {
            text = installedVer?.let { "v$it → v${game.version}" } ?: "v${game.version}"
            setTextColor(Color.parseColor("#7DD3FC"))
            textSize = 14f
        }
        titleRow.addView(titleTv)
        titleRow.addView(verTv)

        val descTv = TextView(this).apply {
            text = "${game.category} • ${game.sizeMb} MB • ${game.notes}"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            setPadding(0, 6, 0, 14)
        }

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = LinearLayout.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 14).apply {
                bottomMargin = 12
            }
        }

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (installedVer != null) {
            actions.addView(makeButton("Pornește", "#16A34A") { launchPackage(game.pkg) })
            if (installedVer != game.version) {
                actions.addView(makeGap(10))
                actions.addView(makeButton("Actualizează", "#D97706") { startDownload(game, progress) })
            }
        } else {
            actions.addView(makeButton("Descarcă & Instalează", "#0284C7") { startDownload(game, progress) })
        }
        actions.addView(makeGap(10))
        actions.addView(makeButton("Detalii", "#1E293B") { showGameDetails(game) })

        card.addView(banner)
        card.addView(titleRow)
        card.addView(descTv)
        card.addView(progress)
        card.addView(actions)
        return card
    }

    private fun buildGameCard(game: LauncherGame): LinearLayout {
        val installedVer = installedVersionName(game.pkg)
        val isInstalled = installedVer != null
        val needsUpdate = installedVer != null && installedVer != game.version

        val borderHex = when {
            needsUpdate -> "#F59E0B"
            isInstalled -> "#22C55E"
            else -> "#334155"
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 18)
            background = makeCardDrawable("#101726", borderHex, 20f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14 }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#1E293B"))
            layoutParams = LinearLayout.LayoutParams(92, 92).apply { rightMargin = 16 }
        }
        loadCoverAsync(game.id, game.coverUrl, thumb)

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameTv = TextView(this).apply {
            text = game.name
            setTextColor(Color.WHITE)
            textSize = 19f
        }
        val metaTv = TextView(this).apply {
            text = "${game.category} • ${game.sizeMb} MB • v${game.version}"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
        }
        infoCol.addView(nameTv)
        infoCol.addView(metaTv)

        val statusBadge = TextView(this).apply {
            text = when {
                needsUpdate -> "UPDATE"
                isInstalled -> "INSTALAT"
                else -> "DISPONIBIL"
            }
            setTextColor(
                Color.parseColor(
                    when {
                        needsUpdate -> "#FBBF24"
                        isInstalled -> "#4ADE80"
                        else -> "#38BDF8"
                    }
                )
            )
            textSize = 12f
        }

        top.addView(thumb)
        top.addView(infoCol)
        top.addView(statusBadge)

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = LinearLayout.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 12).apply {
                topMargin = 10
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
        }

        if (isInstalled) {
            row.addView(makeButton("Pornește", "#16A34A") { launchPackage(game.pkg) })
            if (needsUpdate) {
                row.addView(makeGap(8))
                row.addView(makeButton("Actualizează", "#D97706") { startDownload(game, progress) })
            }
            row.addView(makeGap(8))
            row.addView(makeButton("Dezinstalează", "#991B1B") { uninstallPackage(game.pkg) })
        } else {
            row.addView(makeButton("Descarcă", "#0284C7") { startDownload(game, progress) })
        }
        row.addView(makeGap(8))
        row.addView(makeButton("Info", "#1E293B") { showGameDetails(game) })

        card.addView(top)
        card.addView(progress)
        card.addView(row)
        return card
    }

    private fun renderDownloadsTab() {
        val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        val apks = dir?.listFiles()?.filter { it.extension.equals("apk", true) }.orEmpty()

        val header = TextView(this).apply {
            text = "APK-uri descărcate (${apks.size})"
            setTextColor(Color.WHITE)
            textSize = 20f
            setPadding(0, 0, 0, 12)
        }
        contentContainer.addView(header)

        if (activeDownloadId != -1L) {
            contentContainer.addView(makeButton("Anulează descărcarea activă", "#7F1D1D") {
                cancelActiveDownload()
                renderDownloadsTab()
            })
            contentContainer.addView(makeGap(12))
        }

        if (apks.isEmpty()) {
            contentContainer.addView(TextView(this).apply {
                text = "Nu există fișiere APK salvate."
                setTextColor(Color.parseColor("#94A3B8"))
            })
            return
        }

        for (file in apks) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 16, 20, 16)
                background = makeCardDrawable("#101726", "#334155", 18f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 12 }
            }
            val label = TextView(this).apply {
                text = "${file.name} (${file.length() / (1024 * 1024)} MB)"
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            card.addView(label)
            card.addView(makeButton("Instalează", "#0284C7") { installLocalFile(file) })
            card.addView(makeGap(8))
            card.addView(makeButton("Șterge", "#7F1D1D") {
                file.delete()
                renderDownloadsTab()
            })
            contentContainer.addView(card)
        }
    }

    private fun renderSettingsTab() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 22, 24, 22)
            background = makeCardDrawable("#101726", "#334155", 20f)
        }

        val label = TextView(this).apply {
            text = "URL Catalog JSON (GitHub Raw)"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(0, 0, 0, 10)
        }
        val input = EditText(this).apply {
            setText(currentJsonUrl())
            setTextColor(Color.WHITE)
            background = makeCardDrawable("#0B1120", "#475569", 14f)
            setPadding(18, 14, 18, 14)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
        }
        row.addView(makeButton("Salvează & Sync", "#16A34A") {
            prefs.edit().putString("games_json_url", input.text.toString().trim()).apply()
            activeTab = "CATALOG"
            syncCatalog()
        })
        row.addView(makeGap(10))
        row.addView(makeButton("Reset implicit", "#334155") {
            prefs.edit().putString("games_json_url", defaultJsonUrl).apply()
            input.setText(defaultJsonUrl)
        })

        card.addView(label)
        card.addView(input)
        card.addView(row)
        contentContainer.addView(card)
    }

    private fun loadCoverAsync(id: String, url: String, target: ImageView) {
        if (url.isBlank()) return
        coverCache.get(id)?.let {
            target.setImageBitmap(it)
            return
        }
        val cacheFile = File(cacheDir, "covers/$id.png")
        thread {
            val bmp = try {
                if (cacheFile.exists()) {
                    BitmapFactory.decodeFile(cacheFile.absolutePath)
                } else {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 6000
                    }
                    val decoded = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    if (decoded != null) {
                        cacheFile.parentFile?.mkdirs()
                        FileOutputStream(cacheFile).use { out ->
                            decoded.compress(Bitmap.CompressFormat.PNG, 85, out)
                        }
                    }
                    decoded
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                coverCache.put(id, bmp)
                runOnUiThread { target.setImageBitmap(bmp) }
            }
        }
    }

    private fun startDownload(game: LauncherGame, progressBar: ProgressBar) {
        if (game.apkUrl.isBlank()) {
            Toast.makeText(this, "Lipsește apkUrl pentru ${game.name}", Toast.LENGTH_SHORT).show()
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
        activeProgressBar = progressBar
        progressBar.visibility = LinearLayout.VISIBLE
        progressBar.progress = 0
        statusText.text = "Descărcare APK: 0%"
        handler.post(downloadPoller)
    }

    private fun cancelActiveDownload() {
        if (activeDownloadId != -1L) {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.remove(activeDownloadId)
        }
        stopPoller("Descărcare oprită")
    }

    private fun stopPoller(msg: String) {
        handler.removeCallbacks(downloadPoller)
        activeDownloadId = -1L
        activeProgressBar?.visibility = LinearLayout.GONE
        activeProgressBar = null
        statusText.text = msg
    }

    private fun installFromDownloadManager(downloadId: Long) {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val uri = dm.getUriForDownloadedFile(downloadId) ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun installLocalFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.provider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun installedVersionName(pkg: String): String? {
        if (pkg.isBlank()) return null
        return try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(pkg, 0).versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun launchPackage(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) startActivity(intent)
        else Toast.makeText(this, "Nu pot lansa $pkg", Toast.LENGTH_SHORT).show()
    }

    private fun uninstallPackage(pkg: String) {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
    }

    private fun showGameDetails(game: LauncherGame) {
        AlertDialog.Builder(this)
            .setTitle(game.name)
            .setMessage(
                "ID: ${game.id}\nPackage: ${game.pkg}\nVersiune: ${game.version}\n" +
                    "Categorie: ${game.category}\nDimensiune: ${game.sizeMb} MB\n" +
                    "Note: ${game.notes}\nURL: ${game.apkUrl}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun makeCardDrawable(bgHex: String, strokeHex: String, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = radius
            setStroke(2, Color.parseColor(strokeHex))
        }

    private fun makeButton(label: String, bgHex: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            isAllCaps = false
            background = makeCardDrawable(bgHex, bgHex, 14f)
            setPadding(18, 10, 18, 10)
            setOnClickListener { onClick() }
        }

    private fun makeGap(dp: Int): TextView = TextView(this).apply { width = dp * 2 }

    override fun onResume() {
        super.onResume()
        if (allGames.isNotEmpty()) renderActiveTab()
    }

    override fun onDestroy() {
        handler.removeCallbacks(downloadPoller)
        super.onDestroy()
    }
}
