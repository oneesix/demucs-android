package com.androidemucs.stemtest

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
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
    }

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("stemtest", MODE_PRIVATE) }

    private var modelFile: File? = null
    private var model4File: File? = null
    private var stems = 6 // model in use: 6 or 4 stems (saved as "stems")
    private var songUri: Uri? = null
    private var threads = 2
    private var gpu = true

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
    private lateinit var resCard: LinearLayout
    private lateinit var resTime: TextView
    private lateinit var stemsBox: LinearLayout

    private val players = HashMap<String, MediaPlayer>()
    private val playBtns = HashMap<String, Button>()
    private val playBars = HashMap<String, ProgressBar>()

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
            var any = false
            for ((name, mp) in players) {
                if (mp.isPlaying) {
                    any = true
                    val d = mp.duration
                    if (d > 0) playBars[name]?.progress = (mp.currentPosition.toLong() * 1000 / d).toInt()
                }
            }
            if (any) ui.postDelayed(this, 200)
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
        stems = if (prefs.getInt("stems", 6) == 4) 4 else 6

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
        statusTxt = TextView(this).apply { visibility = View.GONE }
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

        // Result card
        resCard = card("")
        resCard.visibility = View.GONE
        val rRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rRow.addView(TextView(this).apply {
            text = "Hasil"
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        resTime = muted("")
        rRow.addView(resTime)
        resCard.addView(rRow)
        stemsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resCard.addView(stemsBox)
        root.addView(resCard)

        val existing = File(File(filesDir, "model"), MODEL_NAME)
        if (existing.isFile && existing.length() > 1_000_000) setModel(existing, "tersimpan")
        val existing4 = File(File(filesDir, "model"), MODEL4_NAME)
        if (existing4.isFile && existing4.length() > 1_000_000) setModel4(existing4, "tersimpan")
        // The saved choice; 4 stem only once its file is there.
        val saved = stems
        stemsGroup.check(if (saved == 4 && model4File != null) 204 else 206)
        stems = saved
        showStems()
        loadInfo(ramGb)
        refresh()
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        stopAllPlayers()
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
                songTxt.text = displayName(uri)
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

    private fun startSeparation() {
        val model = activeModel() ?: return
        val useStems = activeStems()
        val uri = songUri ?: return
        if (busy) return
        busy = true
        running = true
        cancelled = false
        stopAllPlayers()
        setStatus(null)
        resCard.visibility = View.GONE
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
        Thread {
            val raw = File(cacheDir, "raw.f32")
            val prepared = File(cacheDir, "prepared.f32")
            val outDir = File(filesDir, "out").apply { mkdirs() }
            try {
                NativeEngine.loadModel(model.path)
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

                report(0.05f, "Menyiapkan audio")
                NativeEngine.prepareInput(
                    raw.path, dec.sampleRate, dec.channels, prepared.path,
                    NativeEngine.ProgressListener { f, _ ->
                        report(0.05f + f * 0.03f, "Menyiapkan audio")
                        !cancelled
                    },
                )
                raw.delete()

                sepStart = SystemClock.elapsedRealtime()
                report(0.08f, "Memisahkan stem")
                NativeEngine.separate(
                    prepared.path, outDir.path,
                    selected = NativeEngine.SOURCES.take(useStems).toSet(),
                    threads = useThreads, gpu = useGpu,
                    listener = NativeEngine.ProgressListener { f, _ ->
                        sepFrac = f
                        report(0.08f + f * 0.92f, "Memisahkan stem")
                        !cancelled
                    },
                )
                val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
                val mode = (if (useGpu) "GPU" else "CPU") + ", $useThreads segmen, $useStems stem"
                ui.post { showResults(outDir, "Selesai ${fmt(secs)} · $mode") }
            } catch (e: CancellationException) {
                ui.post { setStatus("Dibatalkan.") }
            } catch (e: Throwable) {
                ui.post { setStatus("Gagal: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                raw.delete()
                prepared.delete()
                running = false
                busy = false
                ui.post {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    progCard.visibility = View.GONE
                    refresh()
                }
            }
        }.start()
    }

    // ---------- results and playback ----------

    private fun showResults(outDir: File, summary: String) {
        resTime.text = summary
        stemsBox.removeAllViews()
        playBtns.clear()
        playBars.clear()
        for (name in NativeEngine.SOURCES) {
            val f = File(outDir, "$name.wav")
            if (!f.isFile) continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val btn = Button(this).apply {
                text = "▶"
                setOnClickListener { toggle(name, f) }
            }
            val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            mid.addView(TextView(this).apply { text = name.replaceFirstChar { it.uppercase() } })
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
            mid.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(8)))
            row.addView(btn, LinearLayout.LayoutParams(dp(64), WRAP_CONTENT))
            row.addView(mid, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
            row.addView(muted("%.1f MB".format(f.length() / 1e6)).apply { setPadding(dp(8), 0, 0, 0) })
            stemsBox.addView(row)
            playBtns[name] = btn
            playBars[name] = bar
        }
        resCard.visibility = View.VISIBLE
    }

    private fun toggle(name: String, file: File) {
        val btn = playBtns[name] ?: return
        var mp = players[name]
        if (mp == null) {
            mp = MediaPlayer()
            try {
                mp.setDataSource(file.path)
                mp.prepare()
            } catch (e: Exception) {
                mp.release()
                Toast.makeText(this, "Gagal memutar: ${e.message}", Toast.LENGTH_SHORT).show()
                return
            }
            mp.setOnCompletionListener {
                it.seekTo(0)
                btn.text = "▶"
                playBars[name]?.progress = 0
            }
            players[name] = mp
        }
        if (mp.isPlaying) {
            mp.pause()
            btn.text = "▶"
        } else {
            mp.start()
            btn.text = "⏸"
            ui.removeCallbacks(playTicker)
            ui.post(playTicker)
        }
    }

    private fun stopAllPlayers() {
        ui.removeCallbacks(playTicker)
        for (mp in players.values) {
            try { mp.release() } catch (_: Exception) {}
        }
        players.clear()
    }
}
