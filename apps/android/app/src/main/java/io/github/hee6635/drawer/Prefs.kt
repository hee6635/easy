package io.github.hee6635.drawer

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom

/** 이 폰에 저장하는 설정. 웹앱의 연결 링크(phonedrawer://join?d=…)로 채워진다. */
class Prefs(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("drawer", Context.MODE_PRIVATE)

    var url: String get() = sp.getString("url", "") ?: ""; set(v) = sp.edit().putString("url", v).apply()
    var key: String get() = sp.getString("key", "") ?: ""; set(v) = sp.edit().putString("key", v).apply()
    var code: String get() = sp.getString("code", "") ?: ""; set(v) = sp.edit().putString("code", v).apply()
    var skip: String get() = sp.getString("skip", "") ?: ""; set(v) = sp.edit().putString("skip", v).apply()
    var access: String get() = sp.getString("access", "") ?: ""; set(v) = sp.edit().putString("access", v).apply()
    var refresh: String get() = sp.getString("refresh", "") ?: ""; set(v) = sp.edit().putString("refresh", v).apply()
    var autoCopy: Boolean get() = sp.getBoolean("autoCopy", true); set(v) = sp.edit().putBoolean("autoCopy", v).apply()
    var notify: Boolean get() = sp.getBoolean("notify", true); set(v) = sp.edit().putBoolean("notify", v).apply()
    var status: String get() = sp.getString("status", "연결 안 됨") ?: ""; set(v) = sp.edit().putString("status", v).apply()

    val device: String
        get() {
            var d = sp.getString("device", "") ?: ""
            if (d.isEmpty()) {
                val b = ByteArray(4); SecureRandom().nextBytes(b)
                d = "android-" + b.joinToString("") { "%02x".format(it) }
                sp.edit().putString("device", d).apply()
            }
            return d
        }

    val ready: Boolean get() = url.isNotEmpty() && key.isNotEmpty() && code.isNotEmpty()

    /** 연결 링크를 읽어 저장. 성공하면 true */
    fun applyJoin(link: String): Boolean {
        val m = Regex("(?:[?&]d=|#join=)([A-Za-z0-9_\\-]+)").find(link.trim()) ?: return false
        return try {
            val json = String(Base64.decode(m.groupValues[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)
            val o = JSONObject(json)
            val u = o.optString("u"); val k = o.optString("k"); val c = o.optString("c")
            if (u.isEmpty() || k.isEmpty() || c.isEmpty()) return false
            if (u != url) { access = ""; refresh = "" }
            url = u; key = k; code = c
            skip = o.optString("dev")
            true
        } catch (e: Exception) {
            false
        }
    }

    fun leave() {
        sp.edit().remove("code").remove("access").remove("refresh").putString("status", "연결 안 됨").apply()
    }
}
