package io.github.hee6635.drawer

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Supabase 연결: 익명 로그인 · 서랍 들어가기 · 파일 받기 · 실시간. 웹앱 · PC 앱과 같은 표와 규칙을 쓴다. */
class Supa(private val p: Prefs) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json".toMediaType()

    class ApiError(val status: Int, body: String) : Exception("HTTP $status: ${body.take(200)}")

    private fun base() = p.url.trimEnd('/')

    private fun call(method: String, path: String, body: String?, auth: Boolean, extra: Map<String, String> = emptyMap()): ByteArray {
        val b = Request.Builder().url(base() + path)
            .header("apikey", p.key)
            .header("Authorization", "Bearer " + if (auth) p.access else p.key)
        extra.forEach { (k, v) -> b.header(k, v) }
        val rb = body?.toRequestBody(jsonType)
        when (method) {
            "GET" -> b.get()
            "POST" -> b.post(rb ?: ByteArray(0).toRequestBody(null))
            "DELETE" -> if (rb != null) b.delete(rb) else b.delete()
        }
        http.newCall(b.build()).execute().use { r ->
            val bytes = r.body?.bytes() ?: ByteArray(0)
            if (!r.isSuccessful) throw ApiError(r.code, String(bytes))
            return bytes
        }
    }

    private fun saveAuth(raw: ByteArray) {
        val o = JSONObject(String(raw))
        val a = o.optString("access_token"); val r = o.optString("refresh_token")
        if (a.isEmpty()) throw Exception("로그인 응답을 읽지 못했어요")
        p.access = a; p.refresh = r
    }

    /** 저장된 토큰을 새로 고치고, 없거나 안 되면 익명으로 새로 로그인 */
    fun ensureSession() {
        if (p.refresh.isNotEmpty()) {
            try { refresh(); return } catch (_: Exception) {}
        }
        saveAuth(call("POST", "/auth/v1/signup", "{\"data\":{}}", auth = false, extra = mapOf("Content-Type" to "application/json")))
    }

    fun refresh() {
        val body = JSONObject().put("refresh_token", p.refresh).toString()
        saveAuth(call("POST", "/auth/v1/token?grant_type=refresh_token", body, auth = false))
    }

    /** 연결 코드로 서랍에 들어가 서랍 번호를 받는다 (켤 때마다 불러도 됨) */
    fun join(): String {
        val body = JSONObject().put("code", p.code).toString()
        val raw = String(call("POST", "/rest/v1/rpc/join_drawer", body, auth = true))
        return raw.trim().trim('"')
    }

    fun itemsSince(drawer: String, since: String): List<JSONObject> {
        val q = "select=*&drawer_id=eq.$drawer&created_at=gt." + URLEncoder.encode(since, "UTF-8") + "&order=created_at.asc"
        val arr = JSONArray(String(call("GET", "/rest/v1/items?$q", null, auth = true)))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun download(path: String): ByteArray {
        val enc = path.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return call("GET", "/storage/v1/object/authenticated/files/$enc", null, auth = true)
    }

    fun realtimeUrl(): String =
        base().replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") +
            "/realtime/v1/websocket?apikey=" + URLEncoder.encode(p.key, "UTF-8") + "&vsn=1.0.0"

    /** 실시간: 서랍의 새 항목(INSERT)을 듣는다 */
    fun listen(drawer: String, l: Listener): WebSocket {
        val topic = "realtime:drawer-$drawer"
        var ref = 0
        val ws = http.newWebSocket(Request.Builder().url(realtimeUrl()).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val change = JSONObject().put("event", "INSERT").put("schema", "public").put("table", "items").put("filter", "drawer_id=eq.$drawer")
                val config = JSONObject()
                    .put("broadcast", JSONObject().put("self", false))
                    .put("presence", JSONObject().put("key", ""))
                    .put("postgres_changes", JSONArray().put(change))
                val payload = JSONObject().put("config", config).put("access_token", p.access)
                ref++
                webSocket.send(JSONObject().put("topic", topic).put("event", "phx_join").put("payload", payload).put("ref", "$ref").put("join_ref", "$ref").toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = try { JSONObject(text) } catch (_: Exception) { return }
                val pl = m.optJSONObject("payload") ?: JSONObject()
                when (m.optString("event")) {
                    "phx_reply" -> if (m.optString("topic") == topic) {
                        if (pl.optString("status") == "ok") l.onReady() else l.onFail("실시간 참여 거절")
                    }
                    "phx_error", "phx_close" -> if (m.optString("topic") == topic) l.onFail("실시간 채널 닫힘")
                    "system" -> if (pl.optString("status") == "error") l.onFail("실시간 오류: " + pl.optString("message"))
                    "postgres_changes" -> {
                        val d = pl.optJSONObject("data") ?: return
                        if (d.optString("type") == "INSERT") d.optJSONObject("record")?.let { l.onItem(it) }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = l.onFail("실시간 끊김: " + (t.message ?: ""))
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = l.onFail("실시간 닫힘")
        })
        return ws
    }

    fun heartbeat(ws: WebSocket, n: Int) {
        ws.send(JSONObject().put("topic", "phoenix").put("event", "heartbeat").put("payload", JSONObject()).put("ref", "hb$n").toString())
    }

    fun sendToken(ws: WebSocket, drawer: String) {
        ws.send(JSONObject().put("topic", "realtime:drawer-$drawer").put("event", "access_token").put("payload", JSONObject().put("access_token", p.access)).put("ref", "tk").toString())
    }

    interface Listener {
        fun onReady()
        fun onItem(o: JSONObject)
        fun onFail(why: String)
    }
}
