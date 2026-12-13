package ru.tvcast

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.tvcast.databinding.ActivityMainBinding
import ru.tvcast.databinding.ItemMediaBinding

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var server: MediaServer
    private val adapter = MediaAdapter()

    private val items = mutableListOf<MediaItem>()
    private var nextId = 1
    private var current = -1
    private var device: TvDevice? = null
    private var paused = false
    private var volume: Int? = null
    private var slideshow: Job? = null

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val prefs by lazy { getSharedPreferences("tv", Context.MODE_PRIVATE) }

    private val picker = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(100)
    ) { uris -> if (uris.isNotEmpty()) addUris(uris) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        server = MediaServer(this).also { it.start() }

        b.grid.layoutManager = GridLayoutManager(this, 3)
        b.grid.adapter = adapter

        b.btnSearch.setOnClickListener { search() }
        b.btnIr.setOnClickListener { startActivity(Intent(this, ru.tvcast.ir.RemoteActivity::class.java)) }
        b.btnPick.setOnClickListener {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }
        b.btnPrev.setOnClickListener { stopSlideshow(); show(current - 1) }
        b.btnNext.setOnClickListener { stopSlideshow(); show(current + 1) }
        b.btnPause.setOnClickListener { togglePause() }
        b.btnStop.setOnClickListener { stopAll() }
        b.btnVolDown.setOnClickListener { changeVolume(-3) }
        b.btnVolUp.setOnClickListener { changeVolume(+3) }
        b.btnSlideshow.setOnClickListener { if (slideshow == null) startSlideshow() else stopSlideshow() }

        restoreDevice()
        handleShare(intent)
        if (device == null) search()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onDestroy() {
        releaseLocks()
        server.stop()
        super.onDestroy()
    }

    // ---------- Телевизор ----------

    private fun search() {
        b.progress.visibility = View.VISIBLE
        b.btnSearch.isEnabled = false
        b.tvStatus.setText(R.string.searching)
        b.deviceList.removeAllViews()
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { Dlna.discover(this@MainActivity) } }
            b.progress.visibility = View.GONE
            b.btnSearch.isEnabled = true
            val list = found.getOrDefault(emptyList())
            when {
                found.isFailure -> b.tvStatus.text = "Ошибка поиска: ${found.exceptionOrNull()?.message}"
                list.isEmpty() -> b.tvStatus.text =
                    "Телевизор не найден. Проверьте, что ТВ включён и в той же Wi‑Fi сети."
                list.size == 1 -> selectDevice(list[0])
                else -> {
                    b.tvStatus.text = "Найдено: ${list.size}. Выберите телевизор:"
                    list.forEach { d ->
                        val btn = MaterialButton(
                            this@MainActivity, null,
                            com.google.android.material.R.attr.materialButtonOutlinedStyle
                        )
                        btn.text = d.name
                        btn.setOnClickListener { selectDevice(d) }
                        b.deviceList.addView(
                            btn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        )
                    }
                }
            }
        }
    }

    private fun selectDevice(d: TvDevice) {
        device = d
        volume = null
        b.deviceList.removeAllViews()
        b.tvName.text = d.name
        b.tvStatus.text = "Подключено · ${d.host}"
        b.btnSearch.text = "Сменить телевизор"
        prefs.edit()
            .putString("name", d.name).putString("host", d.host)
            .putString("avt", d.avTransportUrl).putString("rc", d.renderingControlUrl)
            .apply()
    }

    private fun restoreDevice() {
        val avt = prefs.getString("avt", null) ?: return
        selectDevice(
            TvDevice(
                prefs.getString("name", "Телевизор")!!, prefs.getString("host", "")!!,
                avt, prefs.getString("rc", null)
            )
        )
        b.tvStatus.text = "Последний телевизор · ${device?.host}"
    }

    // ---------- Файлы ----------

    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            val first = items.size
            addUris(uris) { if (device != null) show(first) }
        }
    }

    private fun addUris(uris: List<Uri>, then: (() -> Unit)? = null) {
        lifecycleScope.launch {
            val newItems = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { describe(it) }.getOrNull() } }
            newItems.forEach { server.register(it) }
            items += newItems
            adapter.notifyDataSetChanged()
            b.emptyHint.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            b.grid.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            then?.invoke()
        }
    }

    private fun describe(uri: Uri): MediaItem {
        var name = "file"
        var size = -1L
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        if (size <= 0) {
            size = runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1
        }
        val mime = contentResolver.getType(uri) ?: when (name.substringAfterLast('.').lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "png" -> "image/png"
            else -> "image/jpeg"
        }
        return MediaItem(nextId++, uri, name, mime, size)
    }

    // ---------- Показ на ТВ ----------

    private fun show(index: Int) {
        val d = device
        if (d == null) {
            toast("Сначала найдите телевизор")
            return
        }
        if (items.isEmpty()) return
        val i = (index + items.size) % items.size
        val item = items[i]
        val prev = current
        current = i
        paused = false
        adapter.notifyItemChanged(i)
        if (prev in items.indices) adapter.notifyItemChanged(prev)
        b.remote.visibility = View.VISIBLE
        b.nowPlaying.text = "Отправляю: ${item.name}"
        b.btnPause.text = "⏸"
        b.btnPause.isEnabled = item.isVideo
        if (item.isVideo) acquireLocks()

        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val url = server.urlFor(item, d.host)
                    Dlna.play(d, url, item.name, item.mime, item.size)
                }
            }
            if (current != i) return@launch
            r.onSuccess { b.nowPlaying.text = "На экране: ${item.name}" }
                .onFailure {
                    b.nowPlaying.text = "Не получилось: ${it.message}"
                    toast("Телевизор не ответил. Попробуйте «Найти телевизор» ещё раз.")
                }
        }
    }

    private fun togglePause() {
        val d = device ?: return
        val wasPaused = paused
        paused = !paused
        b.btnPause.text = if (paused) "▶" else "⏸"
        tvCall { if (wasPaused) Dlna.resume(d) else Dlna.pause(d) }
    }

    private fun stopAll() {
        stopSlideshow()
        val d = device ?: return
        tvCall { Dlna.stop(d) }
        val prev = current
        current = -1
        if (prev in items.indices) adapter.notifyItemChanged(prev)
        b.remote.visibility = View.GONE
        releaseLocks()
    }

    private fun changeVolume(delta: Int) {
        val d = device ?: return
        if (d.renderingControlUrl == null) { toast("Этот ТВ не даёт менять громкость"); return }
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val now = volume ?: Dlna.getVolume(d) ?: 20
                    val v = (now + delta).coerceIn(0, 100)
                    Dlna.setVolume(d, v)
                    v
                }
            }
            r.onSuccess { volume = it; toast("Громкость: $it") }
                .onFailure { toast("Не удалось изменить громкость") }
        }
    }

    private fun startSlideshow() {
        if (items.none { !it.isVideo }) { toast("Добавьте фото для слайд‑шоу"); return }
        b.btnSlideshow.setText(R.string.slideshow_off)
        slideshow = lifecycleScope.launch {
            var i = if (current >= 0) current else -1
            while (isActive) {
                i = nextPhoto(i) ?: break
                show(i)
                delay(5000)
            }
        }
    }

    private fun nextPhoto(from: Int): Int? {
        for (k in 1..items.size) {
            val j = (from + k + items.size) % items.size
            if (!items[j].isVideo) return j
        }
        return null
    }

    private fun stopSlideshow() {
        slideshow?.cancel()
        slideshow = null
        b.btnSlideshow.setText(R.string.slideshow_on)
    }

    private fun tvCall(block: () -> Unit) {
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching(block) }
            r.onFailure { toast("ТВ: ${it.message}") }
        }
    }

    /** Чтобы видео не обрывалось, когда экран телефона гаснет. */
    private fun acquireLocks() {
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvcast:wifi").apply { acquire() }
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvcast:cpu").apply { acquire(3 * 60 * 60 * 1000L) }
        }
    }

    private fun releaseLocks() {
        wifiLock?.let { if (it.isHeld) it.release() }; wifiLock = null
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- Сетка превью ----------

    private val thumbs = LruCache<Int, Bitmap>(80)

    private inner class Holder(val v: ItemMediaBinding) : RecyclerView.ViewHolder(v.root)

    private inner class MediaAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val item = items[position]
            h.v.badge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            h.v.selected.visibility = if (position == current) View.VISIBLE else View.GONE
            h.v.root.setOnClickListener {
                stopSlideshow()
                show(h.bindingAdapterPosition)
            }
            h.v.thumb.tag = item.id
            val cached = thumbs.get(item.id)
            if (cached != null) {
                h.v.thumb.setImageBitmap(cached)
                return
            }
            h.v.thumb.setImageDrawable(null)
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) { runCatching { thumbnail(item) }.getOrNull() }
                if (bmp != null) {
                    thumbs.put(item.id, bmp)
                    if (h.v.thumb.tag == item.id) h.v.thumb.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun thumbnail(item: MediaItem): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { return contentResolver.loadThumbnail(item.uri, Size(320, 320), null) }
        }
        return if (item.isVideo) {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(this@MainActivity, item.uri)
                    getFrameAtTime(1_000_000)
                } finally {
                    release()
                }
            }
        } else {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (opts.outWidth / (sample * 2) >= 320 && opts.outHeight / (sample * 2) >= 320) sample *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
        }
    }
}
