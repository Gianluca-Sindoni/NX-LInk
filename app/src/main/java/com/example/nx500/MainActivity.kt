package com.example.nx500

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.*
import android.widget.*
import android.window.OnBackInvokedDispatcher
import org.w3c.dom.Element
import java.net.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread

data class Photo(
    val name: String, val full: String, val preview: String, val thumb: String,
    val video: Boolean, val date: String, val size: Long = 0,
    val raw: String? = null, val rawSize: Long = 0, val time: Long = 0
) {
    val file = if ('.' in name) name else name + if (video) ".mp4" else ".jpg"
    val key get() = if (size > 0) "${file.lowercase()}|$size" else file.lowercase()
}

class MainActivity : Activity() {
    private val agent = "SEC_RVF_ML_Pixel"
    private val service = "urn:schemas-upnp-org:service:ContentDirectory:1"
    private val photos = mutableListOf<Photo>()
    private val selected = linkedSetOf<Photo>()
    private var callback: ServerSocket? = null
    private val thumbs = Executors.newFixedThreadPool(2)
    private val previews = Executors.newSingleThreadExecutor()
    @Volatile private var viewing = false
    @Volatile private var uiReady = false
    private val pending = AtomicInteger()
    private val saved = ConcurrentHashMap<String, Uri>()
    private val rows = mutableListOf<Any>()
    private val angles = ConcurrentHashMap<String, Float>()
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 4).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val accent = Color.rgb(79, 195, 247)
    private val dark = Color.rgb(16, 17, 20)
    private val langs = listOf(
        "it" to "Italiano",
        "en" to "English",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch"
    )
    private var lang = "it"
    private lateinit var adapter: BaseAdapter
    private lateinit var grid: ListView
    private var card = false
    private var newestFirst = true
    private var dragging = false
    private var adding = true
    private var anchor: Photo? = null
    private var last: Photo? = null
    private var before = setOf<Photo>()
    private var touchX = 0f
    private var touchY = 0f
    private lateinit var sortIcon: View
    private lateinit var home: View
    private lateinit var gallery: View
    private lateinit var status: TextView
    private lateinit var subtitle: TextView
    private lateinit var heading: TextView
    private lateinit var connectButton: Button
    private lateinit var cardButton: Button
    private lateinit var langButton: Button
    private lateinit var spinner: ProgressBar
    private lateinit var closeIcon: View
    private lateinit var actionIcon: ImageView
    private lateinit var badge: TextView

    private lateinit var downloadBar: LinearLayout
    private lateinit var downloadLabel: TextView
    private lateinit var downloadProgress: ProgressBar
    private lateinit var cancelDownloadBtn: Button

    private var downloadService: DownloadService? = null
    private var bound = false
    private val serviceListener: (DownloadState) -> Unit = { st ->
        pending.set(if (st.active) (st.total - st.completed).coerceAtLeast(1) else 0)
        runOnUiThread { if (uiReady) renderDownloadBar(st) }
    }
    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? DownloadService.LocalBinder)?.service() ?: return
            downloadService = svc
            bound = true
            svc.addListener(serviceListener)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            downloadService?.removeListener(serviceListener)
            downloadService = null
            bound = false
        }
    }

    private fun t(itText: String, en: String, es: String, fr: String, de: String) = when (lang) {
        "en" -> en
        "es" -> es
        "fr" -> fr
        "de" -> de
        else -> itText
    }

    private fun currentLocale(): Locale = when (lang) {
        "en" -> Locale.ENGLISH
        "es" -> Locale("es", "ES")
        "fr" -> Locale.FRENCH
        "de" -> Locale.GERMAN
        else -> Locale.ITALY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(value: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun round(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(32).toFloat() }

    private fun icon(type: Int, action: () -> Unit) = ImageView(this).apply {
        setImageDrawable(Icon(type, dp(2).toFloat()))
        background = round(Color.argb(110, 0, 0, 0))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { action() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        lang = getPreferences(MODE_PRIVATE).getString("lang", "it") ?: "it"

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!handleBack()) finish()
            }
        }

        status = text("", 15f, Color.LTGRAY)
        spinner = ProgressBar(this).apply { visibility = View.INVISIBLE }
        connectButton = Button(this).apply {
            isAllCaps = false; textSize = 17f
            setTextColor(dark); background = round(accent)
            setPadding(dp(32), 0, dp(32), 0)
            setOnClickListener { connectNow() }
        }
        cardButton = Button(this).apply {
            isAllCaps = false; textSize = 17f
            setTextColor(accent); background = round(Color.rgb(35, 37, 42))
            setPadding(dp(32), 0, dp(32), 0)
            setOnClickListener { openCard() }
            setOnLongClickListener { showCardFolderDialog(); true }
        }
        langButton = Button(this).apply {
            isAllCaps = false; textSize = 13f
            setTextColor(Color.WHITE); background = round(Color.rgb(35, 37, 42))
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { showLanguagePicker() }
        }

        home = FrameLayout(this).apply {
            addView(langButton, FrameLayout.LayoutParams(-2, dp(38), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(16), dp(16), 0)
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(32), 0, dp(32), 0)
                addView(ImageView(context).apply { setImageDrawable(Icon(3, dp(3).toFloat())) }, dp(96), dp(96))
                addView(text("NX Link", 34f))
                addView(status, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(32)) })
                addView(connectButton, -2, dp(56))
                addView(cardButton, LinearLayout.LayoutParams(-2, dp(56)).apply { setMargins(0, dp(12), 0, dp(12)) })
                addView(spinner)
            }, FrameLayout.LayoutParams(-1, -1))
        }

        adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(i: Int) = rows[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getViewTypeCount() = 2
            override fun getItemViewType(i: Int) = if (rows[i] is String) 0 else 1
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val row = rows[i]
                if (row is String) return (old as? TextView ?: text("", 14f)).apply {
                    gravity = Gravity.START
                    setPadding(dp(12), dp(16), dp(12), dp(8))
                    text = day(row)
                    setOnClickListener { toggleDay(row) }
                }
                val line = old as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                    val side = resources.displayMetrics.widthPixels / 3
                    repeat(3) {
                        addView(FrameLayout(context).apply {
                            addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, -1)
                            addView(text("✓", 11f).apply { background = round(Color.argb(150, 0, 0, 0)); gravity = Gravity.CENTER },
                                FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(6)) })
                            addView(View(context), -1, -1)
                            addView(text("", 14f, dark).apply { gravity = Gravity.CENTER },
                                FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START).apply { setMargins(dp(6), dp(6), 0, 0) })
                            setPadding(dp(1), dp(1), dp(1), dp(1))
                        }, side, side)
                    }
                }
                repeat(3) { bind(line.getChildAt(it) as FrameLayout, (row as List<*>).getOrNull(it) as Photo?) }
                return line
            }
        }
        grid = object : ListView(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                touchX = ev.x; touchY = ev.y
                if (!dragging) return super.dispatchTouchEvent(ev)
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    dragging = false
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                } else dragTo()
                return true
            }
        }.apply {
            divider = null
            adapter = this@MainActivity.adapter
        }
        heading = text("", 20f).apply { gravity = Gravity.START }
        subtitle = text("", 12f, Color.LTGRAY).apply { gravity = Gravity.START; maxLines = 1 }
        closeIcon = icon(4) {
            if (selected.isEmpty()) photos.clear() else selected.clear()
            refresh()
        }
        sortIcon = icon(5) { newestFirst = !newestFirst; sortCard(); refresh() }
        actionIcon = icon(1) {
            if (selected.isEmpty()) { if (card) openCard() else connectNow() } else {
                ask(selected.toList()) { selected.clear(); refresh() }
            }
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(closeIcon)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), 0, 0, 0)
                addView(heading); addView(subtitle)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(sortIcon)
            badge = text("", 11f, dark).apply {
                gravity = Gravity.CENTER
                background = round(accent)
                minWidth = dp(20); minHeight = dp(20)
                setPadding(dp(5), 0, dp(5), 0)
            }
            addView(FrameLayout(context).apply {
                addView(actionIcon, FrameLayout.LayoutParams(dp(48), dp(48)))
                addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            })
        }

        downloadLabel = text("", 12f, Color.WHITE).apply { gravity = Gravity.START; maxLines = 1 }
        downloadProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        cancelDownloadBtn = Button(this).apply {
            isAllCaps = false; textSize = 13f
            setTextColor(Color.WHITE); background = round(Color.rgb(120, 32, 32))
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                downloadService?.cancelAll() ?: startService(
                    Intent(this@MainActivity, DownloadService::class.java)
                        .setAction(DownloadService.ACTION_CANCEL)
                        .putExtra(DownloadService.EXTRA_LANG, lang)
                )
            }
        }
        downloadBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(28, 30, 35))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(downloadLabel)
                addView(downloadProgress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })
            addView(cancelDownloadBtn, -2, dp(36))
        }

        gallery = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(downloadBar)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(dark); fitsSystemWindows = true
            addView(home); addView(gallery)
        })
        uiReady = true
        applyLanguage()
        refresh()
        requestStartupPermissions()
        bindDownloadService()
    }

    private fun showLanguagePicker() {
        val labels = langs.map { it.second }.toTypedArray()
        val currentIdx = langs.indexOfFirst { it.first == lang }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(t("Lingua", "Language", "Idioma", "Langue", "Sprache"))
            .setSingleChoiceItems(labels, currentIdx) { dlg, which ->
                lang = langs[which].first
                getPreferences(MODE_PRIVATE).edit().putString("lang", lang).apply()
                applyLanguage()
                refresh()
                dlg.dismiss()
            }
            .show()
    }

    private fun showCardFolderDialog() {
        AlertDialog.Builder(this)
            .setTitle(t("Cartella SD", "SD Card Folder", "Carpeta SD", "Dossier SD", "SD-Ordner"))
            .setMessage(
                t(
                    "Seleziona la cartella DCIM della fotocamera NX.",
                    "Select the DCIM folder of your NX camera.",
                    "Selecciona la carpeta DCIM de tu cámara NX.",
                    "Sélectionnez le dossier DCIM de votre appareil NX.",
                    "Wähle den DCIM-Ordner deiner NX-Kamera."
                )
            )
            .setPositiveButton(t("Continua", "Continue", "Continuar", "Continuer", "Weiter")) { _, _ ->
                pickFolder()
            }
            .setNegativeButton(t("Annulla", "Cancel", "Cancelar", "Annuler", "Abbrechen"), null)
            .show()
    }

    private fun applyLanguage() {
        status.text = t(
            "Avvia MobileLink sulla fotocamera\ne collegati al suo Wi-Fi",
            "Start MobileLink on the camera\nand connect to its Wi-Fi",
            "Inicia MobileLink en la cámara\ny conéctate a su Wi-Fi",
            "Lancez MobileLink sur l'appareil\net connectez-vous à son Wi-Fi",
            "Starte MobileLink auf der Kamera\nund verbinde dich mit ihrem WLAN"
        )
        connectButton.text = t("Connetti fotocamera", "Connect camera", "Conectar cámara", "Connecter l'appareil", "Kamera verbinden")
        cardButton.text = t("Leggi scheda SD", "Read SD card", "Leer tarjeta SD", "Lire carte SD", "SD-Karte lesen")
        cancelDownloadBtn.text = t("Annulla", "Cancel", "Cancelar", "Annuler", "Abbrechen")
        langButton.text = lang.uppercase(Locale.ROOT)
    }

    private fun requestStartupPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != PackageManager.PERMISSION_GRANTED) {
            needed.add("android.permission.ACCESS_LOCAL_NETWORK")
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            needed.add("android.permission.POST_NOTIFICATIONS")
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1)
        }
    }

    private fun handleBack(): Boolean {
        if (selected.isNotEmpty()) {
            selected.clear()
            refresh()
            return true
        }
        if (photos.isNotEmpty()) {
            photos.clear()
            refresh()
            return true
        }
        return false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!handleBack()) super.onBackPressed()
    }

    private fun bindDownloadService() {
        try {
            val intent = Intent(this, DownloadService::class.java)
            bindService(intent, serviceConn, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {}
    }

    private fun renderDownloadBar(st: DownloadState) {
        if (!st.active) {
            downloadBar.visibility = View.GONE
            adapter.notifyDataSetChanged()
            return
        }
        downloadBar.visibility = View.VISIBLE
        val tot = st.total.coerceAtLeast(1)
        val done = st.completed.coerceAtMost(tot)
        val of = t("di", "of", "de", "sur", "von")
        downloadLabel.text = "$done $of $tot · ${st.currentFile} (${st.filePercent}%)"
        downloadProgress.max = tot * 100
        downloadProgress.progress = (done * 100 + st.filePercent).coerceAtMost(tot * 100)
        subtitle.text = st.message
    }

    private fun connectNow() {
        card = false
        photos.clear(); selected.clear(); refresh()
        connectButton.isEnabled = false; spinner.visibility = View.VISIBLE
        task {
            try { connect() } finally {
                runOnUiThread { connectButton.isEnabled = true; spinner.visibility = View.INVISIBLE }
            }
        }
    }

    private fun bind(cell: FrameLayout, photo: Photo?) {
        val image = cell.getChildAt(0) as ImageView
        cell.visibility = if (photo == null) View.INVISIBLE else View.VISIBLE
        image.tag = photo
        if (photo == null) return
        val marked = photo in selected
        image.setBackgroundColor(Color.rgb(35, 37, 42))
        val veil = cell.getChildAt(2)
        veil.background = if (marked) GradientDrawable().apply {
            setColor(Color.argb(60, 79, 195, 247)); setStroke(dp(3), accent); cornerRadius = dp(14).toFloat()
        } else null
        image.clipToOutline = true
        image.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) =
                o.setRoundRect(0, 0, v.width, v.height, if (marked) dp(15).toFloat() else 0f)
        }
        image.invalidateOutline()
        for (v in listOf(image, veil)) { v.scaleX = if (marked) 0.92f else 1f; v.scaleY = v.scaleX }
        val circle = cell.getChildAt(3) as TextView
        circle.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        circle.text = if (marked) "✓" else ""
        circle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (marked) accent else Color.argb(90, 0, 0, 0)); setStroke(dp(2), Color.WHITE)
        }
        cell.getChildAt(1).visibility = if (saved.containsKey(photo.key)) View.VISIBLE else View.GONE
        image.setOnClickListener { if (selected.isEmpty()) preview(photos.indexOf(photo)) else toggle(photo) }
        image.setOnLongClickListener { startDrag(photo); true }
        image.setImageBitmap(cache.get(photo.thumb))
        if (cache.get(photo.thumb) == null && photo.thumb.isNotEmpty()) thumbs.execute {
            while (viewing || pending.get() > 0) Thread.sleep(200)
            if (image.tag != photo) return@execute
            try {
                val bitmap = cache.get(photo.thumb) ?: load(photo.thumb, 320, photo) ?: return@execute
                cache.put(photo.thumb, bitmap)
                runOnUiThread { if (image.tag == photo) image.setImageBitmap(bitmap) }
            } catch (_: Exception) {}
        }
    }

    private fun day(date: String) = try {
        LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", currentLocale()))
    } catch (_: Exception) { date }

    private fun toggleDay(date: String) {
        val group = photos.filter { it.date == date }
        if (selected.containsAll(group)) selected.removeAll(group.toSet()) else selected.addAll(group)
        refresh()
    }

    private fun scan() {
        saved.clear()
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        listOf(
            images to "Pictures/NX Photo/",
            images to "Pictures/NX Photo raw/",
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/NX Photo/"
        ).forEach { (store, folder) ->
            try {
                contentResolver.query(store, arrayOf("_id", "_display_name", "_size"), "relative_path LIKE ?", arrayOf(folder), null)?.use {
                    while (it.moveToNext()) {
                        val rawName = it.getString(1) ?: continue
                        val name = rawName.lowercase().replace(Regex(" \\(\\d+\\)(?=\\.)"), "")
                        val uri = ContentUris.withAppendedId(store, it.getLong(0))
                        saved[name] = uri
                        saved["$name|${it.getLong(2)}"] = uri
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun stream(url: String) =
        if (url.startsWith("content:")) contentResolver.openInputStream(Uri.parse(url))!!
        else open(url).inputStream

    private fun openCard() {
        val permission = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_IMAGES"
        else "android.permission.READ_EXTERNAL_STORAGE"
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(permission), 2)
        val tree = getPreferences(MODE_PRIVATE).getString("tree", null)
        if (tree == null) {
            showCardFolderDialog()
            return
        }
        card = true
        photos.clear(); selected.clear(); refresh()
        spinner.visibility = View.VISIBLE
        say(t("Leggo la scheda...", "Reading card...", "Leyendo tarjeta...", "Lecture de la carte...", "Lese Karte..."))
        task {
            try {
                val root = Uri.parse(tree)
                val found = readFolder(root, DocumentsContract.getTreeDocumentId(root))
                runOnUiThread {
                    photos.clear(); photos.addAll(found); sortCard(); scan(); refresh()
                    say(
                        if (found.isEmpty()) t(
                            "Nessuna foto in questa cartella (tieni premuto per cambiarla)",
                            "No photos in this folder (long press to change)",
                            "No hay fotos en esta carpeta (mantén pulsado para cambiar)",
                            "Aucune photo dans ce dossier (appui long pour changer)",
                            "Keine Fotos in diesem Ordner (lang drücken zum Ändern)"
                        ) else t(
                            "Tocca per vedere, tieni premuto per selezionare",
                            "Tap to view, long press to select",
                            "Toca para ver, mantén pulsado para seleccionar",
                            "Touchez pour voir, appui long pour sélectionner",
                            "Tippen zum Ansehen, lang drücken zum Auswählen"
                        )
                    )
                }
            } catch (_: Exception) {
                runOnUiThread {
                    say(t("Scheda non leggibile", "Card unreadable", "Tarjeta ilegible", "Carte illisible", "Karte nicht lesbar"))
                    showCardFolderDialog()
                }
            } finally {
                runOnUiThread { spinner.visibility = View.INVISIBLE }
            }
        }
    }

    private fun sortCard() {
        if (newestFirst) photos.sortByDescending { it.time } else photos.sortBy { it.time }
    }

    private fun pickFolder() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3)

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val tree = data?.data ?: return
        if (request != 3 || result != RESULT_OK) return
        contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        getPreferences(MODE_PRIVATE).edit().putString("tree", tree.toString()).apply()
        openCard()
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        if (!uiReady) return
        scan(); refresh()
    }

    private class Entry(val id: String, val name: String, val size: Long, val time: Long, val folder: Boolean)

    private fun readFolder(tree: Uri, id: String): List<Photo> {
        val entries = mutableListOf<Entry>()
        val columns = arrayOf("document_id", "_display_name", "_size", "last_modified", "mime_type")
        contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)!!.use {
            while (it.moveToNext()) entries.add(
                Entry(it.getString(0), it.getString(1), it.getLong(2),
                    it.getLong(3), it.getString(4) == DocumentsContract.Document.MIME_TYPE_DIR)
            )
        }
        fun uri(e: Entry) = DocumentsContract.buildDocumentUriUsingTree(tree, e.id).toString()
        val files = entries.filter { !it.folder && !it.name.startsWith(".") }
        val raws = files.filter { it.name.endsWith(".srw", true) }
            .associateBy { it.name.substringBeforeLast('.').lowercase() }
        val here = files.filter { it.name.endsWith(".jpg", true) || it.name.endsWith(".mp4", true) }.map {
            val raw = raws[it.name.substringBeforeLast('.').lowercase()]
                .takeIf { _ -> it.name.endsWith(".jpg", true) }
            val date = Instant.ofEpochMilli(it.time).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            Photo(it.name, uri(it), uri(it), uri(it), it.name.endsWith(".mp4", true), date,
                it.size, raw?.let { r -> uri(r) }, raw?.size ?: 0, it.time)
        }
        return here + entries.filter { it.folder && !it.name.startsWith(".") }.flatMap { readFolder(tree, it.id) }
    }

    override fun onResume() {
        super.onResume()
        scan(); refresh()
        downloadService?.currentState()?.let { renderDownloadBar(it) }
    }

    override fun onDestroy() {
        uiReady = false
        if (bound) {
            downloadService?.removeListener(serviceListener)
            unbindService(serviceConn)
            bound = false
        }
        super.onDestroy()
    }

    private fun startDrag(photo: Photo) {
        dragging = true
        anchor = photo; last = photo
        before = selected.toSet()
        adding = photo !in before
        toggle(photo)
        autoScroll.run()
    }

    private fun dragTo() {
        val position = grid.pointToPosition(touchX.toInt().coerceIn(0, grid.width - 1), touchY.toInt())
        val line = rows.getOrNull(position) as? List<*> ?: return
        val column = (touchX * 3 / grid.width).toInt().coerceIn(0, 2)
        val current = line.getOrNull(column) as Photo? ?: return
        if (current == last) return
        last = current
        val all = rows.filterIsInstance<List<*>>().flatten().map { it as Photo }
        val from = all.indexOf(anchor)
        val to = all.indexOf(current)
        if (from < 0 || to < 0) return
        val range = all.subList(minOf(from, to), maxOf(from, to) + 1).toSet()
        selected.clear(); selected.addAll(before)
        if (adding) selected.addAll(range) else selected.removeAll(range)
        refresh()
    }

    private val autoScroll: Runnable = object : Runnable {
        override fun run() {
            if (!dragging) return
            val edge = grid.height * 0.12f
            val step = if (touchY < edge) -dp(10) else if (touchY > grid.height - edge) dp(10) else 0
            if (step != 0) { grid.scrollListBy(step); dragTo() }
            grid.postDelayed(this, 16)
        }
    }

    private fun toggle(photo: Photo) {
        if (!selected.remove(photo)) selected.add(photo)
        refresh()
    }

    private fun refresh() {
        home.visibility = if (photos.isEmpty()) View.VISIBLE else View.GONE
        gallery.visibility = if (photos.isEmpty()) View.GONE else View.VISIBLE
        sortIcon.visibility = if (card && selected.isEmpty()) View.VISIBLE else View.GONE
        (closeIcon as ImageView).setImageDrawable(Icon(if (selected.isEmpty()) 4 else 0, dp(2).toFloat()))
        val cardName = t("Scheda SD", "SD Card", "Tarjeta SD", "Carte SD", "SD-Karte")
        val selWord = t("selezionate", "selected", "seleccionadas", "sélectionnées", "ausgewählt")
        heading.text = if (selected.isEmpty()) "${if (card) cardName else "NX Link"} · ${photos.size}" else "${selected.size} $selWord"
        actionIcon.setImageDrawable(Icon(if (selected.isEmpty()) 2 else 1, dp(2).toFloat()))
        badge.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        badge.text = selected.size.toString()
        rows.clear()
        photos.groupBy { it.date }.forEach { (date, list) ->
            if (date.isNotEmpty()) rows.add(date)
            rows.addAll(list.chunked(3))
        }
        adapter.notifyDataSetChanged()
    }

    private fun ask(list: List<Photo>, done: () -> Unit) {
        fun go(includeRaw: Boolean) {
            enqueueDownloads(list, includeRaw)
            done()
        }
        if (list.none { it.raw != null }) return go(false)
        AlertDialog.Builder(this)
            .setTitle(t("Cosa scarico?", "What to download?", "¿Qué descargar?", "Que télécharger ?", "Was herunterladen?"))
            .setPositiveButton(t("Solo JPG", "JPG only", "Solo JPG", "JPG seul", "Nur JPG")) { _, _ -> go(false) }
            .setNeutralButton("JPG + RAW") { _, _ -> go(true) }
            .show()
    }

    private fun enqueueDownloads(list: List<Photo>, includeRaw: Boolean) {
        val tasks = mutableListOf<DownloadTask>()
        list.forEach { photo ->
            if (!saved.containsKey(photo.key)) {
                tasks.add(DownloadTask(photo.file, photo.full, photo.video, false, photo.size, photo.key))
            }
            if (includeRaw && photo.raw != null) {
                val rawName = photo.file.substringBeforeLast('.') + ".SRW"
                val rawKey = "${rawName.lowercase()}|${photo.rawSize}"
                if (!saved.containsKey(rawKey)) {
                    tasks.add(DownloadTask(rawName, photo.raw, false, true, photo.rawSize, rawKey))
                }
            }
        }
        if (tasks.isEmpty()) {
            Toast.makeText(this, t("Già presenti", "Already saved", "Ya guardadas", "Déjà présentes", "Bereits vorhanden"), Toast.LENGTH_SHORT).show()
            return
        }
        val encoded = ArrayList(tasks.map {
            listOf(it.fileName, it.url, if (it.video) "1" else "0", if (it.raw) "1" else "0", it.size.toString(), it.key)
                .joinToString("\u001F")
        })
        val intent = Intent(this, DownloadService::class.java)
            .putExtra(DownloadService.EXTRA_LANG, lang)
            .putStringArrayListExtra(DownloadService.EXTRA_TASKS, encoded)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        if (!bound) bindDownloadService()
    }

    private fun preview(start: Int) {
        var index = start
        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar)
        val image = ImageView(this)
        val name = text("", 15f)

        fun setSmoothBitmap(bm: Bitmap, fade: Boolean) {
            image.setImageBitmap(bm)
            if (fade) {
                image.alpha = 0.55f
                image.animate().alpha(1f).setDuration(140).start()
            } else {
                image.alpha = 1f
            }
        }

        fun fetch(i: Int) {
            val photo = photos.getOrNull(i) ?: return
            val key = "big" + photo.preview
            previews.execute {
                if (!viewing || Math.abs(i - index) > 1) return@execute
                if (i != index && pending.get() > 0) return@execute
                try {
                    val bitmap = cache.get(key) ?: load(photo.preview, 1600, photo) ?: return@execute
                    cache.put(key, bitmap)
                    runOnUiThread { if (i == index) setSmoothBitmap(bitmap, true) }
                } catch (e: Exception) { say("Preview: ${e.message}") }
            }
        }
        var sharp = false
        fun zoom(value: Float) {
            val scale = value.coerceIn(1f, 6f)
            image.scaleX = scale; image.scaleY = scale
            val x = image.width * (scale - 1) / 2
            val y = image.height * (scale - 1) / 2
            image.translationX = image.translationX.coerceIn(-x, x)
            image.translationY = image.translationY.coerceIn(-y, y)
            val i = index
            val photo = photos[i]
            if (scale > 1.5f && !sharp && !photo.video) {
                sharp = true
                val src = if (card) photo.full else photo.preview
                val targetSize = if (card) 3200 else 2048
                previews.execute {
                    try {
                        val bitmap = load(src, targetSize, photo) ?: return@execute
                        runOnUiThread { if (i == index) setSmoothBitmap(bitmap, false) }
                    } catch (e: Exception) { say("Zoom: ${e.message}") }
                }
            }
        }
        fun open(i: Int) {
            if (i !in photos.indices) return
            index = i
            sharp = false
            image.scaleX = 1f; image.scaleY = 1f; image.translationX = 0f; image.translationY = 0f
            val photo = photos[i]
            name.text = photo.name
            val cachedBig = cache.get("big" + photo.preview)
            setSmoothBitmap(cachedBig ?: cache.get(photo.thumb), false)
            if (cachedBig == null) fetch(i)
            fetch(i + 1); fetch(i - 1)
        }

        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                zoom(image.scaleX * d.scaleFactor)
                return true
            }
        })
        val swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoom(if (image.scaleX > 1f) 1f else 3f)
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                val x = image.width * (image.scaleX - 1) / 2
                val y = image.height * (image.scaleY - 1) / 2
                image.translationX = (image.translationX - dx).coerceIn(-x, x)
                image.translationY = (image.translationY - dy).coerceIn(-y, y)
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (image.scaleX == 1f && !pinch.isInProgress && Math.abs(vx) > Math.abs(vy))
                    open(index + if (vx < 0) 1 else -1)
                return true
            }
        })

        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(icon(4) { dialog.dismiss() })
            addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(1) {
                ask(listOf(photos[index])) {
                    Toast.makeText(context, t("In coda", "Queued", "En cola", "En file", "Eingereiht"), Toast.LENGTH_SHORT).show()
                }
            })
        }
        dialog.setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK); fitsSystemWindows = true
            addView(image, -1, -1)
            setOnTouchListener { _, event -> pinch.onTouchEvent(event); swipe.onTouchEvent(event); true }
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        })
        viewing = true
        dialog.setOnDismissListener { viewing = false }
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        open(start)
    }

    private fun rotation(exif: ExifInterface) =
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f
        }

    private fun angle(photo: Photo): Float = angles[photo.full] ?: run {
        val head = ByteArray(70000)
        var n = 0
        val connection = open(photo.preview).apply { setRequestProperty("Range", "bytes=0-69999") }
        connection.inputStream.let { input ->
            while (n < head.size) {
                val r = input.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
        }
        connection.disconnect()
        val result = rotation(ExifInterface(head.inputStream(0, n)))
        angles[photo.full] = result
        result
    }

    private fun load(url: String, size: Int, photo: Photo): Bitmap? {
        if (url.startsWith("content:") && size <= 320) {
            return contentResolver.loadThumbnail(Uri.parse(url), Size(size, size), null)
        }

        val isContent = url.startsWith("content:")
        val decoded = if (Build.VERSION.SDK_INT >= 28 && isContent) {
            val source = ImageDecoder.createSource(contentResolver, Uri.parse(url))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val maxDim = maxOf(info.size.width, info.size.height)
                var sample = 1
                while (maxDim / (sample * 2) >= size) sample *= 2
                decoder.setTargetSampleSize(sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val data = stream(url).use { it.readBytes() }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, o)
            o.inSampleSize = 1
            while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= size) o.inSampleSize *= 2
            o.inJustDecodeBounds = false
            val rawBitmap = BitmapFactory.decodeByteArray(data, 0, data.size, o) ?: return null
            val own = try { rotation(ExifInterface(data.inputStream())) } catch (_: Exception) { 0f }
            val turn = when {
                own != 0f -> own
                photo.video || size > 320 -> 0f
                else -> try { angle(photo) } catch (_: Exception) { 0f }
            }
            if (turn == 0f) rawBitmap
            else Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, Matrix().apply { postRotate(turn) }, true)
        }
        return decoded
    }

    private fun say(s: String) = runOnUiThread { status.text = s; subtitle.text = s }
    private fun task(block: () -> Unit) = thread {
        try { block() } catch (e: Exception) { say("Errore: $e") }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        setRequestProperty("User-Agent", agent)
        connectTimeout = 8000; readTimeout = 20000
    }

    private fun xml(s: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(s.byteInputStream())

    private fun Element.all(tag: String) =
        getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }

    private fun connect() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val wifi = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return say(t("Collegati prima al Wi-Fi AP_NX500", "Connect to AP_NX500 Wi-Fi first", "Conéctate primero al Wi-Fi AP_NX500", "Connectez-vous d'abord au Wi-Fi AP_NX500", "Verbinde dich zuerst mit AP_NX500"))
        cm.bindProcessToNetwork(wifi)

        val lock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createMulticastLock("nx500").apply { acquire() }
        var location: String? = handshake(cm, wifi)
        val group = InetSocketAddress("239.255.255.250", 1900)
        val nic = NetworkInterface.getByName(cm.getLinkProperties(wifi)?.interfaceName)
        val listener = MulticastSocket(1900)
        listener.joinGroup(group, nic)
        listener.soTimeout = 500
        DatagramSocket().use { socket ->
            wifi.bindSocket(socket)
            socket.soTimeout = 500
            val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\nUSER-AGENT: $agent\r\n\r\n").toByteArray()
            var tries = 0
            while (location == null && tries++ < 10) {
                say("${t("Ricerca", "Searching", "Buscando", "Recherche", "Suche")} $tries/10")
                socket.send(DatagramPacket(msg, msg.size, group))
                val end = System.currentTimeMillis() + 3000
                while (location == null && System.currentTimeMillis() < end) {
                    for (s in listOf(socket, listener)) {
                        try {
                            val p = DatagramPacket(ByteArray(2048), 2048)
                            s.receive(p)
                            val found = Regex("(?im)^LOCATION:\\s*(\\S+)")
                                .find(String(p.data, 0, p.length))?.groupValues?.get(1)
                            if (found != null) location = found
                        } catch (_: SocketTimeoutException) {}
                    }
                }
            }
        }
        listener.close()
        lock.release()
        val base = location ?: return say(t("Nessuna risposta dalla fotocamera", "No response from camera", "Sin respuesta de la cámara", "Aucune réponse de l'appareil", "Keine Antwort von der Kamera"))
        say(t("Leggo l'elenco...", "Reading list...", "Leyendo lista...", "Lecture de la liste...", "Lese Liste..."))
        val desc = xml(open(base).inputStream.bufferedReader().readText()).documentElement
        val dir = desc.all("service").firstOrNull {
            it.all("serviceType")[0].textContent == service
        } ?: return say(t("La fotocamera non offre l'elenco foto", "Camera does not expose photo list", "La cámara no ofrece la lista", "L'appareil ne propose pas la liste", "Kamera bietet keine Fotoliste"))
        browse(URL(URL(base), dir.all("controlURL")[0].textContent).toString(), "0")
        runOnUiThread {
            say(t("Tocca per vedere, tieni premuto per selezionare", "Tap to view, long press to select", "Toca para ver, mantén pulsado para seleccionar", "Touchez pour voir, appui long pour sélectionner", "Tippen zum Ansehen, lang drücken zum Auswählen"))
        }
    }

    private fun handshake(cm: ConnectivityManager, wifi: Network): String? {
        val link = cm.getLinkProperties(wifi) ?: return null
        val me = link.linkAddresses.map { it.address }
            .firstOrNull { it is Inet4Address }?.hostAddress ?: return null
        val camera = link.routes.mapNotNull { it.gateway }
            .firstOrNull { it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress
            ?: (me.substringBeforeLast('.') + ".1")
        say("$me -> $camera")
        if (callback == null) {
            val server = ServerSocket(7789)
            callback = server
            thread {
                while (true) try { server.accept().use { c ->
                    c.soTimeout = 2000
                    val b = ByteArray(8192)
                    var n = 0
                    try {
                        while (n < b.size) {
                            val r = c.getInputStream().read(b, n, b.size - n)
                            if (r < 0) break
                            n += r
                            val t = String(b, 0, n)
                            val head = t.indexOf("\r\n\r\n")
                            val len = Regex("(?i)Content-Length:\\s*(\\d+)").find(t)?.groupValues?.get(1)?.toInt() ?: 0
                            if (head >= 0 && n >= head + 4 + len) break
                        }
                    } catch (_: SocketTimeoutException) {}
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                } } catch (e: Exception) { say("Callback: ${e.message}") }
            }
        }
        for (port in 7788..7791) {
            try {
                Socket().use { c ->
                    wifi.bindSocket(c)
                    c.connect(InetSocketAddress(camera, port), 3000)
                    c.soTimeout = 15000
                    c.getOutputStream().write(("HEAD /mode/control HTTP/1.1\r\n" +
                            "User-Agent: SEC_MODE_PIXEL\r\nConnection: Close\r\nNTS : alive\r\n" +
                            "Content-Length: 0\r\nHOST-Mac : 02:00:00:00:00:00\r\n" +
                            "HOST-Address : $me\r\nHOST-port : $port\r\nHOST-PNumber : none\r\n" +
                            "Access-Method : manual\r\nCALLBACK: <http://$me:7789/eventCallback>\r\n\r\n").toByteArray())
                    val reply = c.getInputStream().bufferedReader().readText()
                    return Regex("http://[^\\s<>\"]+\\.xml").find(reply)?.value
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun browse(control: String, id: String) {
        var start = 0
        do {
            val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:Browse xmlns:u="$service"><ObjectID>$id</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter><StartingIndex>$start</StartingIndex><RequestedCount>50</RequestedCount><SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>"""
            val c = open(control).apply {
                doOutput = true
                setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                setRequestProperty("SOAPACTION", "\"$service#Browse\"")
                outputStream.write(body.toByteArray())
            }
            val reply = xml(c.inputStream.bufferedReader().readText()).documentElement
            val got = reply.all("NumberReturned")[0].textContent.toInt()
            val total = reply.all("TotalMatches")[0].textContent.toInt()
            val result = xml(reply.all("Result")[0].textContent).documentElement
            result.all("container").forEach { browse(control, it.getAttribute("id")) }
            result.all("item").forEach { item ->
                val res = item.all("res")
                val full = res.maxByOrNull { it.getAttribute("size").toLongOrNull() ?: 0 }
                if (full != null) {
                    fun version(vararg tags: String) = tags.firstNotNullOfOrNull { t ->
                        res.firstOrNull { it.getAttribute("protocolInfo").contains(t) }?.textContent
                    }
                    val video = full.getAttribute("protocolInfo").contains("video/")
                    val art = item.all("upnp:albumArtURI").firstOrNull()?.textContent
                    val thumb = version("_TN") ?: art ?: version("_SM") ?: if (video) "" else full.textContent
                    val preview = version("_LRG", "_MED", "_SM") ?: if (video) thumb else full.textContent
                    val name = item.all("dc:title").firstOrNull()?.textContent ?: item.getAttribute("id")
                    val photo = Photo(name, full.textContent, preview, thumb, video,
                        item.all("dc:date").firstOrNull()?.textContent?.take(10) ?: "")
                    runOnUiThread { photos.add(photo) }
                }
            }
            start += got
            runOnUiThread { refresh() }
        } while (got > 0 && start < total)
    }
}

class Icon(private val type: Int, private val stroke: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    override fun draw(c: Canvas) {
        val w = bounds.width() / 24f
        val path = Path()
        fun line(vararg v: Int) {
            path.moveTo(v[0] * w, v[1] * w)
            for (i in 2 until v.size step 2) path.lineTo(v[i] * w, v[i + 1] * w)
        }
        when (type) {
            0 -> { line(5, 5, 19, 19); line(19, 5, 5, 19) }
            1 -> { line(12, 3, 12, 15); line(6, 10, 12, 16, 18, 10); line(4, 21, 20, 21) }
            2 -> {
                path.addArc(RectF(4 * w, 4 * w, 20 * w, 20 * w), 0f, 300f)
                line(20, 4, 20, 9, 15, 9)
            }
            3 -> {
                line(2, 7, 7, 7, 9, 4, 15, 4, 17, 7, 22, 7, 22, 20, 2, 20, 2, 7)
                path.addCircle(12 * w, 13 * w, 4 * w, Path.Direction.CW)
            }
            5 -> {
                line(8, 4, 8, 20); line(4, 8, 8, 4, 12, 8)
                line(16, 20, 16, 4); line(12, 16, 16, 20, 20, 16)
            }
            else -> { line(20, 12, 4, 12); line(11, 5, 4, 12, 11, 19) }
        }
        c.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}