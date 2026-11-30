package io.github.hee6635.drawer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import okhttp3.WebSocket
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 뒤에서 대기하다가 서랍에 새로 들어온 글자 · 사진을 바로 클립보드에 넣는다.
 * 여러 개가 오면 0.7초 간격으로 하나씩 넣어서 키보드 클립보드 내역에 다 쌓이게 한다.
 */
class SyncService : Service() {
    private lateinit var p: Prefs
    private lateinit var supa: Supa
    private val main = Handler(Looper.getMainLooper())
    private val net = Executors.newSingleThreadScheduledExecutor()   // 연결 · 다시 연결
    private val work = Executors.newSingleThreadExecutor()           // 받은 것 하나씩 처리
    private var ws: WebSocket? = null
    private var drawer = ""
    private var gen = 0                    // 연결 번호: 옛 연결의 늦은 소식은 무시
    private var wait = 2L
    private var beat: ScheduledFuture<*>? = null
    private var lastAt = ""
    private var lastOk = 0L
    private var running = false

    companion object {
        const val CH_WAIT = "wait"
        const val CH_GOT = "got"
        const val ID_WAIT = 1
        const val ID_GOT = 2
        const val ACTION_RECONNECT = "reconnect"

        fun start(ctx: Context, reconnect: Boolean = false) {
            val i = Intent(ctx, SyncService::class.java)
            if (reconnect) i.action = ACTION_RECONNECT
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, SyncService::class.java))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        p = Prefs(this)
        supa = Supa(p)
        channels()
        // 인터넷이 다시 잡히면 바로 다시 연결
        val cm = getSystemService(ConnectivityManager::class.java)
        cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { net.execute { if (running && ws == null) reconnectNow() } }
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = waitNotice(p.status)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID_WAIT, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID_WAIT, n)
        if (!p.ready) { setStatus("연결 안 됨"); stopSelf(); return START_NOT_STICKY }
        if (!running || intent?.action == ACTION_RECONNECT) {
            running = true
            net.execute { reconnectNow() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        gen++
        ws?.close(1000, null); ws = null
        beat?.cancel(false)
        super.onDestroy()
    }

    // ---------- 연결 ----------

    private fun reconnectNow() {
        gen++
        val my = gen
        ws?.close(1000, null); ws = null
        beat?.cancel(false)
        if (!running || !p.ready) return
        setStatus("연결 중…")
        try {
            supa.ensureSession()
            drawer = supa.join()
        } catch (e: Exception) {
            val m = e.message ?: ""
            if (m.contains("bad code")) { setStatus("연결 코드가 맞지 않아요"); return }
            retryLater(my, "다시 연결 중…")
            return
        }
        val resume = lastAt.isNotEmpty() && System.currentTimeMillis() - lastOk < 3 * 60_000
        if (lastAt.isEmpty()) lastAt = nowIso()
        ws = supa.listen(drawer, object : Supa.Listener {
            override fun onReady() {
                if (my != gen) return
                wait = 2
                lastOk = System.currentTimeMillis()
                setStatus("동기화됨")
                if (resume) net.execute {
                    try { supa.itemsSince(drawer, lastAt).forEach { enqueue(it) } } catch (_: Exception) {}
                }
            }
            override fun onItem(o: JSONObject) { if (my == gen) enqueue(o) }
            override fun onFail(why: String) { if (my == gen) { ws = null; retryLater(my, "다시 연결 중…") } }
        })
        // 25초마다 살아 있다고 알리고, 50분마다 토큰을 새로 받아 보낸다
        var n = 0
        beat = net.scheduleWithFixedDelay({
            if (my != gen) return@scheduleWithFixedDelay
            val w = ws ?: return@scheduleWithFixedDelay
            n++
            supa.heartbeat(w, n)
            if (n % 120 == 0) try { supa.refresh(); supa.sendToken(w, drawer) } catch (_: Exception) {}
        }, 25, 25, TimeUnit.SECONDS)
    }

    private fun retryLater(my: Int, msg: String) {
        if (my != gen || !running) return
        setStatus(msg)
        val d = wait
        wait = (wait * 2).coerceAtMost(60)
        net.schedule({ if (my == gen && running) reconnectNow() }, d, TimeUnit.SECONDS)
    }

    private fun nowIso(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    // ---------- 받은 것 처리 ----------

    private fun enqueue(o: JSONObject) {
        val at = o.optString("created_at")
        if (at > lastAt) lastAt = at
        lastOk = System.currentTimeMillis()
        work.execute {
            try { handle(o) } catch (_: Exception) {}
            Thread.sleep(700)
        }
    }

    private fun handle(o: JSONObject) {
        val dev = o.optString("device")
        if (dev == p.device || (p.skip.isNotEmpty() && dev == p.skip)) return
        if (!p.autoCopy) return
        val name = o.optString("name").ifEmpty { "파일" }
        if (o.optString("kind") == "text") {
            val t = o.optString("text")
            copy(ClipData.newPlainText("폰 서랍", t))
            notice("복사됨", t.replace(Regex("\\s+"), " ").take(80))
            return
        }
        val mime = o.optString("mime")
        val parts = o.optInt("parts", 1).coerceAtLeast(1)
        val path = o.optString("path")
        val data = java.io.ByteArrayOutputStream()
        val paths = if (parts > 1) (0 until parts).map { "$path.p$it" } else listOf(path)
        try { paths.forEach { data.write(supa.download(it)) } } catch (e: Exception) { notice("파일을 받지 못했어요", name); return }
        val bytes = data.toByteArray()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (mime.startsWith("image/") && bounds.outWidth > 0) {
            val f = ClipProvider.save(this, name, bytes)
            val uri = ClipProvider.uriFor(f)
            copy(ClipData.newUri(contentResolver, "사진", uri))
            notice("사진 복사됨", name)
            return
        }
        val where = saveDownload(name, mime, bytes)
        if (where != null) notice("파일 받음", where) else notice("파일을 저장하지 못했어요", name)
    }

    private fun copy(clip: ClipData) {
        val done = CountDownLatch(1)
        main.post {
            try { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip) } catch (_: Exception) {}
            done.countDown()
        }
        done.await(3, TimeUnit.SECONDS)
    }

    /** 사진이 아닌 파일은 다운로드\폰 서랍 에 저장 */
    private fun saveDownload(name: String, mime: String, data: ByteArray): String? {
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safe)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifEmpty { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/폰 서랍")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return null
                contentResolver.openOutputStream(uri)?.use { it.write(data) } ?: return null
            } else {
                val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "폰 서랍").apply { mkdirs() }
                File(dir, safe).writeBytes(data)
            }
            "다운로드/폰 서랍/$safe"
        } catch (_: Exception) { null }
    }

    // ---------- 알림 ----------

    private fun channels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_WAIT, "대기 중", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
        nm.createNotificationChannel(NotificationChannel(CH_GOT, "받은 것", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false); enableVibration(false); setSound(null, null) })
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun waitNotice(status: String): Notification =
        builder(CH_WAIT).setContentTitle("폰 서랍 대기 중").setContentText(status).setOngoing(true).setContentIntent(openApp()).build()

    private fun builder(ch: String): Notification.Builder {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, ch) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(R.drawable.ic_stat).setColor(0xFF0F7A6C.toInt()).setShowWhen(false)
    }

    private fun setStatus(s: String) {
        p.status = s
        getSystemService(NotificationManager::class.java)?.notify(ID_WAIT, waitNotice(s))
    }

    private fun notice(title: String, body: String) {
        if (!p.notify) return
        val n = builder(CH_GOT).setContentTitle(title).setContentText(body).setAutoCancel(true).setContentIntent(openApp()).setTimeoutAfter(8000).build()
        getSystemService(NotificationManager::class.java)?.notify(ID_GOT, n)
    }
}
