package io.github.hee6635.drawer.crema

import android.content.Context
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.security.SecureRandom

/** 서랍 서버 (웹앱 · 폰 앱과 같은 표와 규칙). 크레마는 뒤에서 대기하지 않고, 열 때 · 새로고침 때만 가져온다. */
class Api(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("drawer", Context.MODE_PRIVATE)
    private val url = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key = BuildConfig.SUPABASE_KEY
    private val json = MediaType.parse("application/json")

    var code: String get() = sp.getString("code", "") ?: ""; set(v) { sp.edit().putString("code", v).apply() }
    var drawer: String get() = sp.getString("drawer", "") ?: ""; set(v) { sp.edit().putString("drawer", v).apply() }
    private var access: String get() = sp.getString("access", "") ?: ""; set(v) { sp.edit().putString("access", v).apply() }
    private var refresh: String get() = sp.getString("refresh", "") ?: ""; set(v) { sp.edit().putString("refresh", v).apply() }

    val device: String
        get() {
            var d = sp.getString("device", "") ?: ""
            if (d.isEmpty()) {
                val b = ByteArray(4); SecureRandom().nextBytes(b)
                d = "crema-" + b.joinToString("") { String.format("%02x", it) }
                sp.edit().putString("device", d).apply()
            }
            return d
        }

    val connected: Boolean get() = code.isNotEmpty() || drawer.isNotEmpty()

    class Fail(msg: String) : Exception(msg)

    private fun call(method: String, path: String, body: String?, auth: Boolean = true): ByteArray {
        val b = Request.Builder().url(url + path)
            .header("apikey", key)
            .header("Authorization", "Bearer " + if (auth) access else key)
        when (method) {
            "GET" -> b.get()
            "POST" -> b.post(RequestBody.create(json, body ?: "{}"))
            "DELETE" -> b.delete()
        }
        Net.client(ctx).newCall(b.build()).execute().use { r ->
            val bytes = r.body()?.bytes() ?: ByteArray(0)
            if (!r.isSuccessful) throw Fail("HTTP " + r.code() + ": " + String(bytes).take(160))
            return bytes
        }
    }

    private fun saveAuth(raw: ByteArray) {
        val o = JSONObject(String(raw))
        if (o.optString("access_token").isEmpty()) throw Fail("로그인 응답을 읽지 못했어요")
        access = o.optString("access_token"); refresh = o.optString("refresh_token")
    }

    private fun ensureSession() {
        if (refresh.isNotEmpty()) {
            try { saveAuth(call("POST", "/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh).toString(), auth = false)); return } catch (_: Exception) {}
        }
        saveAuth(call("POST", "/auth/v1/signup", "{\"data\":{}}", auth = false))
    }

    /** 6자리 번호로 연결. 실패하면 이유를 담은 Fail */
    fun joinByPin(pin: String) {
        ensureSession()
        val o = JSONObject(String(call("POST", "/rest/v1/rpc/join_by_pin", JSONObject().put("pin", pin).toString())))
        when (o.optString("error")) {
            "bad pin" -> throw Fail("번호가 맞지 않거나 시간이 지났어요")
            "too many tries" -> throw Fail("너무 많이 틀렸어요. 10분 뒤에 다시 해 주세요")
        }
        drawer = o.optString("drawer")
        code = if (o.isNull("code")) "" else o.optString("code")
    }

    /** 켤 때마다: 토큰을 새로 받고, 코드가 있으면 서랍에 다시 들어간다(로그인 정보가 사라져도 복구) */
    fun reconnect() {
        ensureSession()
        if (code.isNotEmpty()) {
            val id = String(call("POST", "/rest/v1/rpc/join_drawer", JSONObject().put("code", code).toString())).trim().trim('"')
            if (id.isNotEmpty()) drawer = id
        }
    }

    fun leave() { sp.edit().clear().apply() }

    class Item(val o: JSONObject) {
        val id = o.optString("id")
        val kind = o.optString("kind")
        val text = o.optString("text")
        val name = o.optString("name").ifEmpty { "파일" }
        val size = o.optLong("size")
        val mime = o.optString("mime")
        val path = o.optString("path")
        val parts = o.optInt("parts", 1).coerceAtLeast(1)
        val device = o.optString("device")
        val at = o.optString("created_at")
        fun partPaths() = if (parts > 1) (0 until parts).map { "$path.p$it" } else listOf(path)
    }

    fun latest(limit: Int = 60): List<Item> {
        val q = "select=*&drawer_id=eq.$drawer&order=created_at.desc&limit=$limit"
        val arr = JSONArray(String(call("GET", "/rest/v1/items?$q", null)))
        return (0 until arr.length()).map { Item(arr.getJSONObject(it)) }
    }

    fun sendText(t: String) {
        val body = JSONObject().put("drawer_id", drawer).put("kind", "text").put("text", t).put("device", device).toString()
        call("POST", "/rest/v1/items", body)
    }

    /** 파일을 조각째로 받아 바로 파일에 쓴다(메모리를 아끼려고) */
    fun download(it: Item, dest: File) {
        val tmp = File(dest.path + ".part")
        FileOutputStream(tmp).use { out ->
            for (p in it.partPaths()) {
                val enc = p.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
                val req = Request.Builder().url("$url/storage/v1/object/authenticated/files/$enc")
                    .header("apikey", key).header("Authorization", "Bearer $access").build()
                Net.client(ctx).newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw Fail("파일을 받지 못했어요 (" + r.code() + ")")
                    r.body()!!.byteStream().copyTo(out, 64 * 1024)
                }
            }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) throw Fail("파일을 저장하지 못했어요")
    }
}
