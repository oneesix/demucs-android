package com.androidemucs.stemtest

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private class Quality(val label: String, val tag: String, val bitrate: Int)

private val QUALITIES = listOf(
    Quality("Hemat · AAC 96k (±11 MB per lagu 2:26)", "AAC 96k", 96_000),
    Quality("Seimbang · AAC 128k (±14 MB)", "AAC 128k", 128_000),
    Quality("Tinggi · AAC 256k (±28 MB)", "AAC 256k", 256_000),
    Quality("Lossless · WAV (±155 MB)", "WAV", 0),
)

class MainActivity : Activity() {
    private companion object {
        const val REQ_MODEL = 1
        const val REQ_SONG = 2
        const val REQ_MODEL4 = 3
        const val MODEL_NAME = "htdemucs_6s.safetensors"
        // 4-stem model (htdemucs), imported by the user; kept beside the 6s one.
        const val MODEL4_NAME = "htdemucs_4s.safetensors"
        const val MODEL_URL =
            "https://huggingface.co/adefossez/HTDemucs-6s/resolve/3c5ee475be622df764938de97e4281a7b07ffa58/5c90dfd2.safetensors"
        const val MODEL_SHA = "d2a1745f0744721f6b8ca5bf469b67c651ea5ed1b52998cab033b2158609d411"

        // Stem order in the player (a 4-stem song only has the first, second, third and last ones).
        val ORDER = listOf("vocals", "drums", "bass", "guitar", "piano", "other")
        val LABELS = mapOf(
            "vocals" to "Vocals", "drums" to "Drums", "bass" to "Bass",
            "guitar" to "Guitar", "piano" to "Piano", "other" to "Other",
        )
        val COLORS = mapOf(
            "vocals" to 0xFFD97706.toInt(), "drums" to 0xFFDC2626.toInt(), "bass" to 0xFF7C3AED.toInt(),
            "guitar" to 0xFF059669.toInt(), "piano" to 0xFF2563EB.toInt(), "other" to 0xFF6B7280.toInt(),
        )
        // Preset name to the stems it mutes. Presets that mute no stem of the song are hidden.
        val PRESETS: List<Pair<String, List<String>>> = listOf(
            "Original" to emptyList(),
            "Tanpa vokal" to listOf("vocals"),
            "Tanpa drum" to listOf("drums"),
            "Tanpa bass" to listOf("bass"),
            "Tanpa gitar" to listOf("guitar"),
            "Tanpa piano" to listOf("piano"),
            "Hanya vokal" to listOf("drums", "bass", "guitar", "piano", "other"),
        )
    }

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("stemtest", MODE_PRIVATE) }

    private var modelFile: File? = null
    private var model4File: File? = null
    private var stems = 6 // model in use: 6 or 4 stems (saved as "stems")
    private var songUri: Uri? = null
    private var threads = 2
    private var gpu = true
    private var overlapPct = 25 // 25 (Demucs default), 12 or 5
    private var bigCores = false

    @Volatile private var busy = false
    @Volatile private var running = false
    @Volatile private var cancelled = false

    // Progress state, written by the worker thread and read by render().
    @Volatile private var stageName = ""
    @Volatile private var overall = 0f
    @Volatile private var sepFrac = 0f
    @Volatile private var sepStart = 0L
    @Volatile private var t0 = 0L

    private lateinit var modelTxt: TextView
    private lateinit var modelTag: TextView
    private lateinit var modelBar: ProgressBar
    private lateinit var dlBtn: Button
    private lateinit var pickModelBtn: Button
    private lateinit var subTxt: TextView
    private lateinit var model4Txt: TextView
    private lateinit var model4Tag: TextView
    private lateinit var pickModel4Btn: Button
    private lateinit var stemsGroup: RadioGroup
    private lateinit var use4Btn: RadioButton
    private lateinit var songTxt: TextView
    private lateinit var pickSongBtn: Button
    private lateinit var infoTxt: TextView
    private lateinit var goBtn: Button
    private lateinit var statusTxt: TextView
    private lateinit var progCard: LinearLayout
    private lateinit var pStage: TextView
    private lateinit var pPct: TextView
    private lateinit var pBar: ProgressBar
    private lateinit var pElapsed: TextView
    private lateinit var pEta: TextView
    private lateinit var cache: StemCache
    private var quality = 1
    private var quotaGb = 5
    private var songName = ""
    private var songSize = 0L

    private lateinit var playerCard: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playerInfo: TextView
    private lateinit var playBtn: Button
    private lateinit var posBar: SeekBar
    private lateinit var curTxt: TextView
    private lateinit var durTxt: TextView
    private lateinit var chipRow: LinearLayout
    private lateinit var stemRows: LinearLayout
    private lateinit var quotaTxt: TextView
    private lateinit var quotaBar: SeekBar
    private lateinit var cacheSummary: TextView
    private lateinit var clearBtn: Button
    private lateinit var cacheList: LinearLayout

    private var mixer: StemMixer? = null
    private var currentId: String? = null
    private var names: List<String> = emptyList() // stems of the song in the player
    private var vol = IntArray(0)
    private var mute = BooleanArray(0)
    private var solo = BooleanArray(0)
    private var visiblePresets: List<Pair<String, List<String>>> = emptyList()
    private var presetIdx = 0
    private var dragging = false
    private val chipBtns = ArrayList<Button>()
    private val muteBtns = ArrayList<Button>()
    private val soloBtns = ArrayList<Button>()
    private val pctTxts = ArrayList<TextView>()
    private val volBars = ArrayList<SeekBar>()
    private val rowViews = ArrayList<View>()
    private val levelBars = ArrayList<ProgressBar>()
    private val normalText: Int by lazy { TextView(this).currentTextColor }

    private val ticker = object : Runnable {
        override fun run() {
            if (running) {
                render()
                ui.postDelayed(this, 500)
            }
        }
    }

    private val playTicker = object : Runnable {
        override fun run() {
            val m = mixer ?: return
            val p = m.positionMs
            if (!dragging) {
                posBar.progress = p.toInt()
                curTxt.text = fmt(p / 1000.0)
            }
            playBtn.text = if (m.isPlaying) "⏸" else "▶"
            for (i in levelBars.indices) {
                if (i < m.levels.size) levelBars[i].progress = (m.levels[i] * 100).toInt().coerceIn(0, 100)
            }
            ui.postDelayed(this, 200)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val ramGb = mi.totalMem / 1e9
        val defThreads = if (ramGb < 6) 1 else if (ramGb < 10) 2 else 3
        threads = prefs.getInt("threads", defThreads).coerceIn(1, 3)
        gpu = prefs.getBoolean("gpu", true)
        overlapPct = prefs.getInt("overlap", 25).let { if (it == 12 || it == 5) it else 25 }
        bigCores = prefs.getBoolean("bigCores", false)
        stems = if (prefs.getInt("stems", 6) == 4) 4 else 6
        cache = StemCache(this)
        quality = prefs.getInt("quality", 1).coerceIn(0, QUALITIES.size - 1)
        quotaGb = prefs.getInt("quotaGb", 5).coerceIn(1, 20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            fitsSystemWindows = true
            addView(root, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        setContentView(scroll)

        root.addView(TextView(this).apply {
            text = "Stem Split Test"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        subTxt = muted("").apply { setPadding(0, 0, 0, dp(12)) }
        root.addView(subTxt)

        // 1. Model
        val c1 = card("1. MODEL")
        val mRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        modelTxt = TextView(this).apply { text = "Belum ada model" }
        modelTag = muted("kosong")
        mRow.addView(modelTxt, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        mRow.addView(modelTag)
        c1.addView(mRow)
        c1.addView(muted("6 stem · htdemucs_6s · 55 MB"))
        val mBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dlBtn = Button(this).apply { text = "Unduh"; setOnClickListener { downloadModel() } }
        pickModelBtn = Button(this).apply {
            text = "Pilih file"
            setOnClickListener { pick("*/*", REQ_MODEL) }
        }
        mBtns.addView(dlBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        mBtns.addView(pickModelBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        c1.addView(mBtns)
        modelBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
        }
        c1.addView(modelBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(10)))

        // 4-stem model: its own file, so it never replaces the 6-stem one.
        val m4Row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        model4Txt = TextView(this).apply { text = "Belum ada model 4 stem" }
        model4Tag = muted("kosong")
        m4Row.addView(model4Txt, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        m4Row.addView(model4Tag)
        c1.addView(m4Row)
        c1.addView(muted("4 stem · htdemucs · ±80 MB"))
        pickModel4Btn = Button(this).apply {
            text = "Pilih file"
            setOnClickListener { pick("*/*", REQ_MODEL4) }
        }
        c1.addView(pickModel4Btn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        c1.addView(muted("Pakai model:").apply { setPadding(0, dp(8), 0, 0) })
        stemsGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        stemsGroup.addView(RadioButton(this).apply { id = 206; text = "6 stem  " })
        use4Btn = RadioButton(this).apply { id = 204; text = "4 stem  "; isEnabled = false }
        stemsGroup.addView(use4Btn)
        stemsGroup.check(206)
        stemsGroup.setOnCheckedChangeListener { _, id ->
            stems = if (id == 204) 4 else 6
            prefs.edit().putInt("stems", stems).apply()
            showStems()
        }
        c1.addView(stemsGroup)
        root.addView(c1)

        // 2. Song
        val c2 = card("2. LAGU")
        songTxt = muted("Belum dipilih")
        c2.addView(songTxt)
        pickSongBtn = Button(this).apply { text = "Pilih lagu"; setOnClickListener { pick("audio/*", REQ_SONG) } }
        c2.addView(pickSongBtn)
        root.addView(c2)

        // Settings (kept across runs)
        val c3 = card("PENGATURAN")
        c3.addView(muted("Segmen paralel (RAM 4 GB = 1, 8 GB = 2, 12 GB = 3)"))
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        for (n in 1..3) rg.addView(RadioButton(this).apply { id = 100 + n; text = "$n  " })
        rg.check(100 + threads)
        rg.setOnCheckedChangeListener { _, id ->
            threads = id - 100
            prefs.edit().putInt("threads", threads).apply()
        }
        c3.addView(rg)

        c3.addView(muted("Overlap segmen (lebih kecil = lebih cepat)").apply { setPadding(0, dp(8), 0, 0) })
        val og = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        og.addView(RadioButton(this).apply { id = 325; text = "25% · Terbaik (bawaan)" })
        og.addView(RadioButton(this).apply { id = 312; text = "12% · Seimbang" })
        og.addView(RadioButton(this).apply { id = 305; text = "5% · Cepat (sambungan bisa terdengar)" })
        og.check(300 + overlapPct)
        og.setOnCheckedChangeListener { _, id ->
            overlapPct = id - 300
            prefs.edit().putInt("overlap", overlapPct).apply()
        }
        c3.addView(og)
        c3.addView(muted("Hasil dengan overlap berbeda disimpan terpisah di cache."))

        c3.addView(muted("Core CPU").apply { setPadding(0, dp(8), 0, 0) })
        val cg = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        cg.addView(RadioButton(this).apply { id = 401; text = "Semua core (8)" })
        cg.addView(RadioButton(this).apply { id = 402; text = "Hanya core besar (4)" })
        cg.check(if (bigCores) 402 else 401)
        cg.setOnCheckedChangeListener { _, id ->
            bigCores = id == 402
            prefs.edit().putBoolean("bigCores", bigCores).apply()
        }
        c3.addView(cg)

        val sw = Switch(this).apply {
            text = "Pakai GPU (Vulkan)"
            isChecked = gpu
            setOnCheckedChangeListener { _, on ->
                gpu = on
                prefs.edit().putBoolean("gpu", on).apply()
                loadInfo(ramGb)
            }
        }
        c3.addView(sw)
        infoTxt = muted("Memeriksa engine…")
        c3.addView(infoTxt)
        root.addView(c3)

        goBtn = Button(this).apply { text = "Pisahkan stem"; setOnClickListener { startSeparation() } }
        root.addView(goBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        statusTxt = TextView(this).apply {
            visibility = View.GONE
            setTextIsSelectable(true) // long-press to copy the debug report
        }
        root.addView(statusTxt)

        // Progress card
        progCard = card("")
        progCard.visibility = View.GONE
        val pRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pStage = TextView(this).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }
        pPct = TextView(this)
        pRow.addView(pStage, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        pRow.addView(pPct)
        progCard.addView(pRow)
        pBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        progCard.addView(pBar, LinearLayout.LayoutParams(MATCH_PARENT, dp(14)).apply {
            topMargin = dp(8); bottomMargin = dp(4)
        })
        val tRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pElapsed = muted("Berlalu 0:00")
        pEta = muted("Sisa: menghitung…").apply { gravity = Gravity.END }
        tRow.addView(pElapsed, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tRow.addView(pEta, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        progCard.addView(tRow)
        progCard.addView(Button(this).apply {
            text = "Batal"
            setOnClickListener {
                cancelled = true
                try { NativeEngine.cancel() } catch (_: Throwable) {}
            }
        })
        root.addView(progCard)

        // Player and cache
        playerCard = buildPlayerCard()
        playerCard.visibility = View.GONE
        root.addView(playerCard)
        root.addView(buildCacheCard())

        val existing = File(File(filesDir, "model"), MODEL_NAME)
        if (existing.isFile && existing.length() > 1_000_000) setModel(existing, "tersimpan")
        val existing4 = File(File(filesDir, "model"), MODEL4_NAME)
        if (existing4.isFile && existing4.length() > 1_000_000) setModel4(existing4, "tersimpan")
        if (modelFile == null) {
            // Shows what is in files/model, to find out why a saved model is missing.
            val found = File(filesDir, "model").listFiles()
                ?.joinToString { "${it.name} ${it.length() / 1_000_000} MB" }
            modelTxt.text = "Belum ada model (files/model: ${if (found.isNullOrEmpty()) "kosong" else found})"
        }
        // The saved choice; 4 stem only once its file is there.
        val saved = stems
        stemsGroup.check(if (saved == 4 && model4File != null) 204 else 206)
        stems = saved
        showStems()
        loadInfo(ramGb)
        Thread { cache.cleanTmp() }.start()
        refreshCache()
        refresh()
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        stopPlayer()
    }

    override fun onStop() {
        super.onStop()
        // No foreground service yet: pause instead of being killed in the background.
        if (mixer?.isPlaying == true) {
            mixer?.pause()
            playBtn.text = "▶"
        }
    }

    // ---------- small UI helpers ----------

    private fun muted(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(0xFF888888.toInt())
    }

    private fun card(label: String): LinearLayout {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x44888888)
                setColor(0x10888888)
            }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
        }
        if (label.isNotEmpty()) l.addView(muted(label).apply { textSize = 12f })
        return l
    }

    private fun fmt(sec: Double): String {
        val s = Math.round(sec).toInt().coerceAtLeast(0)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    private fun refresh() {
        dlBtn.isEnabled = !busy
        pickModelBtn.isEnabled = !busy
        pickModel4Btn.isEnabled = !busy
        pickSongBtn.isEnabled = !busy
        goBtn.isEnabled = !busy && activeModel() != null && songUri != null
    }

    private fun setStatus(msg: String?) {
        statusTxt.text = msg ?: ""
        statusTxt.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    private fun loadInfo(ramGb: Double) {
        val g = gpu
        Thread {
            val s = try {
                NativeEngine.computeInfo(g)
            } catch (e: Throwable) {
                "Engine gagal dimuat: ${e.message}"
            }
            ui.post { infoTxt.text = "$s · RAM ${"%.1f".format(ramGb)} GB" }
        }.start()
    }

    // ---------- model ----------

    private fun setModel(f: File, note: String) {
        modelFile = f
        modelTxt.text = "${f.name} ($note)"
        modelTag.text = "siap"
        refresh()
    }

    private fun setModel4(f: File, note: String) {
        model4File = f
        model4Txt.text = "${f.name} ($note)"
        model4Tag.text = "siap"
        use4Btn.isEnabled = true
        refresh()
    }

    // Stems the separation will produce: 4 only when chosen and imported.
    private fun activeStems() = if (stems == 4 && model4File != null) 4 else 6

    private fun activeModel(): File? = if (activeStems() == 4) model4File else modelFile

    private fun showStems() {
        subTxt.text = if (activeStems() == 4) {
            "Pisahkan lagu jadi 4 stem (Demucs htdemucs)"
        } else {
            "Pisahkan lagu jadi 6 stem (Demucs htdemucs_6s)"
        }
        if (::goBtn.isInitialized) refresh()
    }

    private fun pick(type: String, req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
        startActivityForResult(i, req)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_MODEL -> importModel(uri)
            REQ_MODEL4 -> importModel(uri, four = true)
            REQ_SONG -> {
                songUri = uri
                songName = displayName(uri)
                songSize = querySize(uri)
                songTxt.text = songName
                songTxt.setTextColor(modelTxt.textColors)
                refresh()
            }
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment ?: "lagu"
    }

    private fun querySize(uri: Uri): Long {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        return 0L
    }

    private fun hex(md: MessageDigest) = md.digest().joinToString("") { "%02x".format(it) }

    private fun importModel(uri: Uri, four: Boolean = false) {
        if (busy) return
        busy = true
        refresh()
        val txt = if (four) model4Txt else modelTxt
        txt.text = "Menyalin model…"
        Thread {
            try {
                val dir = File(filesDir, "model").apply { mkdirs() }
                val part = File(dir, "model.part")
                val dest = File(dir, if (four) MODEL4_NAME else MODEL_NAME)
                val md = MessageDigest.getInstance("SHA-256")
                contentResolver.openInputStream(uri)!!.use { ins ->
                    FileOutputStream(part).use { os ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            md.update(buf, 0, n)
                        }
                    }
                }
                dest.delete()
                if (!part.renameTo(dest)) throw IOException("Gagal menyimpan model")
                if (four) {
                    ui.post { setModel4(dest, "diimpor") }
                } else {
                    val ok = hex(md) == MODEL_SHA
                    ui.post { setModel(dest, if (ok) "SHA-256 cocok" else "SHA-256 beda, tetap dicoba") }
                }
            } catch (e: Exception) {
                ui.post { txt.text = "Gagal: ${e.message}" }
            } finally {
                busy = false
                ui.post { refresh() }
            }
        }.start()
    }

    private fun downloadModel() {
        if (busy) return
        busy = true
        refresh()
        modelBar.progress = 0
        modelBar.visibility = View.VISIBLE
        modelTxt.text = "Mengunduh… 0%"
        Thread {
            try {
                val dir = File(filesDir, "model").apply { mkdirs() }
                val part = File(dir, "model.part")
                val dest = File(dir, MODEL_NAME)
                val c = URL(MODEL_URL).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = true
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                val total = c.contentLengthLong
                val md = MessageDigest.getInstance("SHA-256")
                var done = 0L
                var lastUi = 0L
                c.inputStream.use { ins ->
                    FileOutputStream(part).use { os ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            val now = SystemClock.elapsedRealtime()
                            if (total > 0 && now - lastUi > 200) {
                                lastUi = now
                                val f = done.toFloat() / total
                                ui.post {
                                    modelBar.progress = (f * 1000).toInt()
                                    modelTxt.text = "Mengunduh… ${(f * 100).toInt()}%"
                                }
                            }
                        }
                    }
                }
                if (hex(md) != MODEL_SHA) {
                    part.delete()
                    throw IOException("SHA-256 tidak cocok, file dibuang")
                }
                dest.delete()
                if (!part.renameTo(dest)) throw IOException("Gagal menyimpan model")
                ui.post { setModel(dest, "SHA-256 cocok") }
            } catch (e: Exception) {
                ui.post { modelTxt.text = "Unduh gagal: ${e.message}" }
            } finally {
                busy = false
                ui.post {
                    modelBar.visibility = View.GONE
                    refresh()
                }
            }
        }.start()
    }

    // ---------- separation ----------

    private fun render() {
        val el = (SystemClock.elapsedRealtime() - t0) / 1000.0
        val p = overall.coerceIn(0f, 1f)
        pStage.text = stageName
        pBar.progress = (p * 1000).toInt()
        pPct.text = "${(p * 100).toInt()}%"
        pElapsed.text = "Berlalu ${fmt(el)}"
        val f = sepFrac
        pEta.text = if (f >= 0.05f && sepStart > 0) {
            val s = (SystemClock.elapsedRealtime() - sepStart) / 1000.0
            "Sisa ± ${fmt(s * (1 - f) / f)}"
        } else {
            "Sisa: menghitung…"
        }
    }

    private fun report(o: Float, stage: String) {
        overall = o
        stageName = stage
        ui.post { render() }
    }

    private fun fmtMb(bytes: Long) = "%.1f MB".format(bytes / 1e6)

    private fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60000
        return when {
            m < 1 -> "baru saja"
            m < 60 -> "$m menit lalu"
            m < 1440 -> "${m / 60} jam lalu"
            else -> "${m / 1440} hari lalu"
        }
    }

    private fun startSeparation() {
        val model = activeModel() ?: return
        val useStems = activeStems()
        val uri = songUri ?: return
        if (busy) return
        val useQuality = quality
        val useOverlap = overlapPct
        val useBig = bigCores
        // 25 % keeps the old id, so songs already in the cache still match.
        val id = cache.makeId(songName, songSize, useQuality, useStems) +
            (if (useOverlap != 25) "_o$useOverlap" else "")
        if (cache.has(id)) {
            openEntry(id, "Sudah ada di cache (${QUALITIES[useQuality].tag}). Dibuka tanpa proses ulang.")
            return
        }
        busy = true
        running = true
        cancelled = false
        stopPlayer()
        setStatus(null)
        progCard.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        t0 = SystemClock.elapsedRealtime()
        sepStart = 0L
        sepFrac = 0f
        overall = 0f
        stageName = "Memuat model…"
        render()
        refresh()
        ui.postDelayed(ticker, 500)

        val useThreads = threads
        val useGpu = gpu
        val bitrate = QUALITIES[useQuality].bitrate
        val title = songName.substringBeforeLast('.', songName)
        val quotaBytes = quotaGb * 1_000_000_000L
        val dbg = RenderDebug(this)
        Thread {
            val raw = File(cacheDir, "raw.f32")
            val prepared = File(cacheDir, "prepared.f32")
            val outDir = File(filesDir, "out").apply { mkdirs() }
            val tmp = cache.tmpDir(id)
            try {
                NativeEngine.loadModel(model.path)
                dbg.mark("Muat model")
                val got = NativeEngine.modelSources()
                if (got != useStems) throw IllegalStateException(
                    "File model $useStems stem ternyata model $got stem. Impor file yang benar."
                )
                // Old stems (e.g. guitar/piano from a 6-stem run) must not show up.
                outDir.listFiles()?.forEach { if (it.name.endsWith(".wav")) it.delete() }

                report(0f, "Mendekode audio")
                val dec = AudioDecoder.decodeToRawFloat(
                    this, uri, raw,
                    { f -> report(f * 0.05f, "Mendekode audio") },
                    { cancelled },
                )
                dbg.mark("Dekode audio")

                report(0.05f, "Menyiapkan audio")
                NativeEngine.prepareInput(
                    raw.path, dec.sampleRate, dec.channels, prepared.path,
                    NativeEngine.ProgressListener { f, _ ->
                        report(0.05f + f * 0.03f, "Menyiapkan audio")
                        !cancelled
                    },
                )
                raw.delete()
                dbg.mark("Siapkan audio")

                sepStart = SystemClock.elapsedRealtime()
                dbg.separationStarted()
                report(0.08f, "Memisahkan stem")
                NativeEngine.separate(
                    prepared.path, outDir.path,
                    selected = NativeEngine.SOURCES.take(useStems).toSet(),
                    threads = useThreads, gpu = useGpu,
                    overlap = useOverlap / 100f, bigCores = useBig,
                    listener = NativeEngine.ProgressListener { f, _ ->
                        sepFrac = f
                        dbg.onProgress(f, 0.08f + f * 0.82f)
                        report(0.08f + f * 0.82f, "Memisahkan stem")
                        !cancelled
                    },
                )
                val sepSecs = (SystemClock.elapsedRealtime() - t0) / 1000.0
                dbg.mark("Pisah stem")

                // Keep the result in the cache, as AAC or as the WAV files themselves.
                val tc = SystemClock.elapsedRealtime()
                tmp.deleteRecursively()
                tmp.mkdirs()
                val stemNames = ORDER.filter { File(outDir, "$it.wav").isFile }
                if (stemNames.isEmpty()) throw IllegalStateException("Engine tidak menghasilkan stem")
                if (bitrate == 0) {
                    report(0.95f, "Menyimpan stem")
                    for (n in stemNames) {
                        val src = File(outDir, "$n.wav")
                        val dst = File(tmp, "$n.wav")
                        if (!src.renameTo(dst)) {
                            src.copyTo(dst, overwrite = true)
                            src.delete()
                        }
                    }
                } else {
                    compress(stemNames, outDir, tmp, bitrate)
                }
                val compSecs = (SystemClock.elapsedRealtime() - tc) / 1000.0
                dbg.mark(if (bitrate == 0) "Pindah WAV" else "Kompres AAC")
                cache.writeMeta(tmp, title, useQuality, useStems, sepSecs, dec.seconds)
                cache.dir(id).deleteRecursively()
                if (!tmp.renameTo(cache.dir(id))) throw IOException("Gagal menyimpan ke cache")
                cache.evict(quotaBytes, id)
                dbg.mark("Simpan cache")

                report(0.99f, "Menyiapkan pemutar")
                val (entry, files) = if (bitrate == 0) {
                    loadForPlayback(id) { n, total ->
                        report(0.99f, "Menyiapkan stem $n/$total")
                    }
                } else {
                    // The engine's WAVs are still here: play them directly instead
                    // of decoding the AAC we just wrote (that took ~16 s per stem).
                    val e = cache.list().firstOrNull { it.id == id }
                        ?: throw IllegalStateException("Lagu tidak ada di cache")
                    val playDir = File(cacheDir, "play").apply {
                        deleteRecursively()
                        mkdirs()
                    }
                    val fs = stemNames.map { n ->
                        val src = File(outDir, "$n.wav")
                        val dst = File(playDir, "$n.wav")
                        if (!src.renameTo(dst)) {
                            src.copyTo(dst, overwrite = true)
                            src.delete()
                        }
                        dst
                    }
                    Pair(e, fs)
                }
                cache.touch(id)
                dbg.mark("Siapkan pemutar")
                val mode = (if (useGpu) "GPU" else "CPU") + ", $useThreads segmen, $useStems stem, " +
                    "overlap $useOverlap%" + (if (useBig) ", core besar" else "")
                val info = "Proses ${fmt(sepSecs)} · simpan ${fmt(compSecs)} · $mode · " +
                    "${QUALITIES[useQuality].tag}, ${fmtMb(entry.bytes)}"
                val debug = dbg.report(
                    "Lagu ${fmt(dec.seconds)} · $mode · ${QUALITIES[useQuality].tag}",
                    dec.seconds, "Pisah stem",
                )
                ui.post {
                    setStatus(debug) // a player error from showPlayer replaces it
                    showPlayer(entry, files, info)
                }
            } catch (e: CancellationException) {
                ui.post { setStatus("Dibatalkan.") }
            } catch (e: Throwable) {
                ui.post { setStatus("Gagal: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                raw.delete()
                prepared.delete()
                outDir.listFiles()?.forEach {
                    if (it.name.endsWith(".wav") || it.name.endsWith(".part")) it.delete()
                }
                tmp.deleteRecursively()
                running = false
                busy = false
                ui.post {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    progCard.visibility = View.GONE
                    refresh()
                    refreshCache()
                }
            }
        }.start()
    }

    /** Encodes each stem WAV in [from] to an .m4a in [to], three at a time. */
    private fun compress(stemNames: List<String>, from: File, to: File, bitrate: Int) {
        val pool = Executors.newFixedThreadPool(3)
        val done = AtomicInteger(0)
        try {
            val jobs = stemNames.map { n ->
                pool.submit(Runnable {
                    StemCodec.encodeAac(File(from, "$n.wav"), File(to, "$n.m4a"), bitrate) { cancelled }
                    val d = done.incrementAndGet()
                    report(0.90f + d.toFloat() / stemNames.size * 0.08f, "Mengompres stem $d/${stemNames.size}")
                })
            }
            for (j in jobs) {
                try {
                    j.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------- opening a cached song ----------

    /** Blocking. Returns the entry and one playable WAV per stem (AAC is decoded to a temp folder). */
    private fun loadForPlayback(id: String, onStep: (Int, Int) -> Unit): Pair<CacheEntry, List<File>> {
        val e = cache.list().firstOrNull { it.id == id }
            ?: throw IllegalStateException("Lagu tidak ada di cache")
        val avail = ORDER.filter { File(e.dir, "$it.wav").isFile || File(e.dir, "$it.m4a").isFile }
        if (avail.isEmpty()) throw IllegalStateException("File stem tidak ditemukan")
        val playDir = File(cacheDir, "play").apply {
            deleteRecursively()
            mkdirs()
        }
        val files = ArrayList<File>()
        for ((i, n) in avail.withIndex()) {
            val wav = File(e.dir, "$n.wav")
            if (wav.isFile) {
                files.add(wav)
                continue
            }
            onStep(i + 1, avail.size)
            val out = File(playDir, "$n.wav")
            StemCodec.decodeToWav(File(e.dir, "$n.m4a"), out) { false }
            files.add(out)
        }
        return Pair(e, files)
    }

    private fun openEntry(id: String, note: String? = null) {
        if (busy) return
        busy = true
        refresh()
        stopPlayer()
        setStatus("Menyiapkan stem…")
        Thread {
            try {
                val (e, files) = loadForPlayback(id) { n, total ->
                    ui.post { setStatus("Menyiapkan stem $n/$total…") }
                }
                cache.touch(id)
                val info = "Dari cache · diproses ${fmt(e.procSec)} · ${e.stems} stem · " +
                    "${QUALITIES[e.quality.coerceIn(0, QUALITIES.size - 1)].tag}, ${fmtMb(e.bytes)}"
                ui.post {
                    setStatus(note)
                    showPlayer(e, files, info)
                }
            } catch (t: Throwable) {
                ui.post { setStatus("Gagal membuka: ${t.message ?: t.javaClass.simpleName}") }
            } finally {
                busy = false
                ui.post {
                    refresh()
                    refreshCache()
                }
            }
        }.start()
    }

    // ---------- player ----------

    private fun smallBtn(t: String) = Button(this).apply {
        text = t
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(12), dp(6), dp(12), dp(6))
    }

    private fun styleToggle(b: Button, on: Boolean, color: Int) {
        b.setBackgroundColor(if (on) color else 0x22888888)
        b.setTextColor(if (on) 0xFFFFFFFF.toInt() else normalText)
    }

    private fun styleChip(b: Button, on: Boolean) {
        b.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(if (on) 0xFF5B5BD6.toInt() else 0x22888888)
        }
        b.setTextColor(if (on) 0xFFFFFFFF.toInt() else normalText)
    }

    private fun buildPlayerCard(): LinearLayout {
        val c = card("PLAYER STEM")
        playerTitle = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        playerInfo = muted("")
        c.addView(playerTitle)
        c.addView(playerInfo)

        val tr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        playBtn = Button(this).apply {
            text = "▶"
            textSize = 20f
            setOnClickListener { togglePlay() }
        }
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        posBar = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) curTxt.text = fmt(p / 1000.0)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    dragging = true
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    dragging = false
                    mixer?.seekToMs((sb?.progress ?: 0).toLong())
                }
            })
        }
        val tt = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        curTxt = muted("0:00")
        durTxt = muted("0:00").apply { gravity = Gravity.END }
        tt.addView(curTxt, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tt.addView(durTxt, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        mid.addView(posBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        mid.addView(tt)
        tr.addView(playBtn, LinearLayout.LayoutParams(dp(64), WRAP_CONTENT))
        tr.addView(mid, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        c.addView(tr)

        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hs.addView(chipRow)
        c.addView(hs)

        stemRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(stemRows)
        return c
    }

    private fun buildChips() {
        chipRow.removeAllViews()
        chipBtns.clear()
        visiblePresets = PRESETS.filter { (_, mset) -> mset.isEmpty() || mset.any { it in names } }
        for ((k, p) in visiblePresets.withIndex()) {
            val b = smallBtn(p.first).apply { setOnClickListener { applyPreset(k) } }
            chipRow.addView(b, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(8) })
            chipBtns.add(b)
        }
    }

    private fun buildStemRows() {
        stemRows.removeAllViews()
        muteBtns.clear()
        soloBtns.clear()
        pctTxts.clear()
        volBars.clear()
        rowViews.clear()
        levelBars.clear()
        for ((i, n) in names.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(COLORS[n] ?: 0xFF6B7280.toInt())
                }
            }
            top.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(8) })
            top.addView(TextView(this).apply {
                text = LABELS[n] ?: n
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val mBtn = smallBtn("M").apply { setOnClickListener { mute[i] = !mute[i]; manualChange() } }
            val sBtn = smallBtn("S").apply { setOnClickListener { solo[i] = !solo[i]; manualChange() } }
            val pct = muted("100%").apply {
                gravity = Gravity.END
                minWidth = dp(52)
            }
            top.addView(mBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6) })
            top.addView(sBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6) })
            top.addView(pct)
            val bar = SeekBar(this).apply {
                max = 150
                progress = 100
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            vol[i] = p
                            manualChange()
                        }
                    }

                    override fun onStartTrackingTouch(sb: SeekBar?) {}

                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }
            val lv = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
            row.addView(top)
            row.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            row.addView(lv, LinearLayout.LayoutParams(MATCH_PARENT, dp(4)))
            stemRows.addView(row)
            muteBtns.add(mBtn)
            soloBtns.add(sBtn)
            pctTxts.add(pct)
            volBars.add(bar)
            rowViews.add(row)
            levelBars.add(lv)
        }
    }

    private fun syncViews() {
        val anySolo = solo.any { it }
        for (i in names.indices) {
            if (volBars[i].progress != vol[i]) volBars[i].progress = vol[i]
            pctTxts[i].text = "${vol[i]}%"
            styleToggle(muteBtns[i], mute[i], 0xFFDC2626.toInt())
            styleToggle(soloBtns[i], solo[i], 0xFFCA8A04.toInt())
            rowViews[i].alpha = if (!mute[i] && (!anySolo || solo[i])) 1f else 0.45f
        }
        for ((k, b) in chipBtns.withIndex()) styleChip(b, k == presetIdx)
    }

    private fun manualChange() {
        presetIdx = -1
        syncViews()
        mixer?.setMix(vol, mute, solo)
    }

    private fun applyPreset(k: Int) {
        val mset = visiblePresets[k].second
        for (i in names.indices) {
            vol[i] = 100
            solo[i] = false
            mute[i] = names[i] in mset
        }
        presetIdx = k
        syncViews()
        mixer?.setMix(vol, mute, solo)
    }

    private fun togglePlay() {
        val m = mixer ?: return
        if (m.isPlaying) {
            m.pause()
            playBtn.text = "▶"
        } else {
            m.play()
            playBtn.text = "⏸"
        }
    }

    private fun onTrackEnded() {
        playBtn.text = "▶"
        posBar.progress = 0
        curTxt.text = "0:00"
    }

    private fun showPlayer(e: CacheEntry, files: List<File>, summary: String) {
        releaseMixer()
        val m = try {
            StemMixer(files)
        } catch (ex: Throwable) {
            setStatus("Gagal membuka stem: ${ex.message ?: ex.javaClass.simpleName}")
            return
        }
        mixer = m
        currentId = e.id
        names = files.map { it.nameWithoutExtension }
        vol = IntArray(names.size) { 100 }
        mute = BooleanArray(names.size)
        solo = BooleanArray(names.size)
        m.onEnded = { ui.post { onTrackEnded() } }
        m.onError = { msg -> ui.post { setStatus("Player error: $msg") } }
        buildStemRows()
        buildChips()
        applyPreset(0)
        playerTitle.text = e.title
        playerInfo.text = summary
        posBar.max = m.durationMs.toInt()
        posBar.progress = 0
        curTxt.text = "0:00"
        durTxt.text = fmt(m.durationMs / 1000.0)
        playBtn.text = "▶"
        playerCard.visibility = View.VISIBLE
        ui.removeCallbacks(playTicker)
        ui.post(playTicker)
    }

    private fun releaseMixer() {
        ui.removeCallbacks(playTicker)
        mixer?.release()
        mixer = null
        currentId = null
    }

    private fun stopPlayer() {
        releaseMixer()
        File(cacheDir, "play").deleteRecursively()
        if (::playerCard.isInitialized) playerCard.visibility = View.GONE
    }

    // ---------- cache screen ----------

    private fun buildCacheCard(): LinearLayout {
        val c = card("CACHE STEM")
        c.addView(muted("Kualitas simpan (hasil lama tidak berubah)"))
        val qg = RadioGroup(this)
        for ((i, q) in QUALITIES.withIndex()) {
            qg.addView(RadioButton(this).apply {
                id = 300 + i
                text = q.label
            })
        }
        qg.check(300 + quality)
        qg.setOnCheckedChangeListener { _, id ->
            quality = id - 300
            prefs.edit().putInt("quality", quality).apply()
        }
        c.addView(qg)

        quotaTxt = TextView(this).apply {
            setPadding(0, dp(8), 0, 0)
            text = "Kuota cache: $quotaGb GB"
        }
        c.addView(quotaTxt)
        quotaBar = SeekBar(this).apply {
            max = 19
            progress = quotaGb - 1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        quotaGb = p + 1
                        quotaTxt.text = "Kuota cache: $quotaGb GB"
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    prefs.edit().putInt("quotaGb", quotaGb).apply()
                    val q = quotaGb * 1_000_000_000L
                    val keep = currentId
                    Thread {
                        cache.evict(q, keep)
                        ui.post { refreshCache() }
                    }.start()
                }
            })
        }
        c.addView(quotaBar)
        c.addView(muted("Kalau penuh, lagu paling lama otomatis dihapus."))

        val sRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        cacheSummary = TextView(this).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }
        clearBtn = Button(this).apply {
            text = "Hapus semua"
            setOnClickListener { clearAll() }
        }
        sRow.addView(cacheSummary, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        sRow.addView(clearBtn)
        c.addView(sRow)
        cacheList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(cacheList)
        return c
    }

    private fun refreshCache() {
        Thread {
            val list = cache.list()
            ui.post { drawCache(list) }
        }.start()
    }

    private fun drawCache(list: List<CacheEntry>) {
        cacheSummary.text = "${list.size} lagu · ${fmtMb(list.sumOf { it.bytes })}"
        clearBtn.isEnabled = list.isNotEmpty()
        cacheList.removeAllViews()
        for (e in list) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, 0)
            }
            val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r1.addView(TextView(this).apply {
                text = e.title
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            r1.addView(muted(fmtMb(e.bytes)))
            box.addView(r1)
            val tag = QUALITIES[e.quality.coerceIn(0, QUALITIES.size - 1)].tag
            box.addView(muted("${ago(e.lastUsed)} · $tag · ${e.stems} stem · diproses ${fmt(e.procSec)}"))
            val br = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            br.addView(Button(this).apply {
                text = "Buka"
                setOnClickListener { openEntry(e.id) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            br.addView(Button(this).apply {
                text = "Hapus"
                setOnClickListener { deleteEntry(e.id) }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            box.addView(br)
            cacheList.addView(box)
        }
    }

    private fun deleteEntry(id: String) {
        if (busy) return
        if (id == currentId) stopPlayer()
        Thread {
            cache.delete(id)
            ui.post { refreshCache() }
        }.start()
    }

    private fun clearAll() {
        if (busy) return
        stopPlayer()
        Thread {
            cache.clear()
            ui.post {
                setStatus("Semua cache dihapus.")
                refreshCache()
            }
        }.start()
    }
}
