package io.github.hee6635.drawer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** 설정 화면 하나. 보내기 · 목록은 웹앱이 하고, 이 앱은 뒤에서 받아 자동 복사만 한다. */
class MainActivity : Activity() {
    private lateinit var p: Prefs
    private lateinit var statusView: TextView
    private lateinit var dot: View
    private lateinit var root: LinearLayout
    private val webUrl = "https://hee6635.github.io/easy/"

    // 색 (웹앱과 같은 값)
    private val dark by lazy { (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES }
    private val bg get() = if (dark) 0xFF121413.toInt() else 0xFFF6F6F4.toInt()
    private val card get() = if (dark) 0xFF1A1D1C.toInt() else Color.WHITE
    private val fg get() = if (dark) 0xFFE7EAE9.toInt() else 0xFF1C1F1E.toInt()
    private val sub get() = if (dark) 0xFF9AA19E.toInt() else 0xFF6C726F.toInt()
    private val line get() = if (dark) 0xFF2A2F2D.toInt() else 0xFFE3E4E0.toInt()
    private val tile get() = if (dark) 0xFF232726.toInt() else 0xFFF1F2EF.toInt()
    private val accent get() = if (dark) 0xFF3FBFAB.toInt() else 0xFF0F7A6C.toInt()

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k == "status") runOnUiThread { showStatus() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (!dark && Build.VERSION.SDK_INT >= 23) @Suppress("DEPRECATION") { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        handleLink(intent)
        build()
        if (p.ready) SyncService.start(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
        build()
    }

    override fun onResume() {
        super.onResume()
        p.sp.registerOnSharedPreferenceChangeListener(listener)
        build()
    }

    override fun onPause() {
        p.sp.unregisterOnSharedPreferenceChangeListener(listener)
        super.onPause()
    }

    private fun handleLink(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "phonedrawer") return
        if (p.applyJoin(data.toString())) {
            toast("서랍에 연결했어요")
            SyncService.start(this, reconnect = true)
        } else toast("연결 링크를 읽지 못했어요")
        i.data = null
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun round(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun text(s: String, size: Float, color: Int = fg, bold: Boolean = false) = TextView(this).apply {
        text = s; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun cardBox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(card, 14, line)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) }
    }

    private fun row(label: String, value: String? = null, valueColor: Int = accent, onClick: (() -> Unit)? = null) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(10), 0, dp(10), 0)
        addView(text(label, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (value != null) addView(text(value, 15f, valueColor, bold = true))
        if (onClick != null) { isClickable = true; setOnClickListener { onClick() }; background = round(card, 12) }
    }

    private fun switchRow(label: String, on: Boolean, set: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(10), 0, dp(4), 0)
        addView(text(label, 16f), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(Switch(this@MainActivity).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } })
    }

    private fun pill(label: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(if (primary) Color.WHITE else fg)
        background = round(if (primary) accent else tile, 22)
        stateListAnimator = null
        minHeight = dp(44); minimumHeight = dp(44)
        setOnClickListener { onClick() }
    }

    private fun batteryFree(): Boolean = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true

    private fun build() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(32))
        }
        // 머리: 이름 + 상태
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), dp(4), dp(4)) }
        head.addView(text("폰 서랍", 22f, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        dot = View(this)
        head.addView(dot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(6) })
        statusView = text("", 13f, sub)
        head.addView(statusView)
        root.addView(head)
        showStatus()

        // 연결 (안 됐을 때 · 바꿀 때)
        val join = cardBox().apply { setPadding(dp(14), dp(14), dp(14), dp(14)) }
        val field = EditText(this).apply {
            hint = if (p.ready) "다른 서랍 연결 링크" else "연결 링크 붙여넣기"
            setHintTextColor(sub); setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = round(tile, 12); setPadding(dp(14), dp(12), dp(14), dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        join.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        join.addView(pill("연결", true) {
            if (p.applyJoin(field.text.toString())) {
                toast("서랍에 연결했어요"); SyncService.start(this, reconnect = true); build()
            } else toast("연결 링크가 아니에요. 웹앱의 '다른 폰 연결 → 링크 복사'로 복사해 주세요")
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        join.addView(pill("웹앱 열기", false) { open(webUrl) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

        if (!p.ready) root.addView(join)

        // 설정
        val box = cardBox()
        box.addView(switchRow("받으면 자동 복사", p.autoCopy) { p.autoCopy = it })
        box.addView(switchRow("알림 보이기", p.notify) { p.notify = it })
        if (!batteryFree()) box.addView(row("배터리 사용 제한 풀기", "필요", 0xFFE5484D.toInt()) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })
        box.addView(row("웹앱 열기", null) { open(webUrl) })
        if (p.ready) box.addView(row("이 폰 자동 복사 끊기", null) {
            p.leave(); SyncService.stop(this); toast("끊었어요"); build()
        })
        root.addView(box)
        if (p.ready) root.addView(join)

        val scroll = ScrollView(this).apply { setBackgroundColor(bg); isFillViewport = true; addView(root) }
        setContentView(scroll)
    }

    private fun showStatus() {
        val s = if (p.ready) p.status else "연결 안 됨"
        statusView.text = s
        val c = when {
            s == "동기화됨" -> 0xFF22C55E.toInt()
            s.contains("중") -> sub
            else -> 0xFFE5484D.toInt()
        }
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
    }

    private fun open(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) {}
    }
}
