package io.github.hee6635.drawer.crema

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 크레마(전자잉크)용 폰 서랍. 흑백 · 큰 글씨 · 애니메이션 없음 · 스크롤 대신 쪽 넘기기.
 * 화면: 연결(6자리 번호) / 목록 / 글 크게 보기 / 글 쓰기
 */
class MainActivity : Activity() {
    private lateinit var api: Api
    private var items: List<Api.Item> = emptyList()
    private var page = 0
    private val perPage = 4
    private var status = ""
    private var busy = false

    private val ink = Color.BLACK
    private val paper = Color.WHITE
    private val gray = 0xFF555555.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(this)
        window.setBackgroundDrawable(ColorDrawable(paper))
        window.setWindowAnimations(0)
        if (Build.VERSION.SDK_INT in 23..28 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        // 시험용: 가상 기기에서 서버 없이 목록 화면을 그려 본다 (am start --ez demo true)
        if (intent.getBooleanExtra("demo", false)) {
            demo = true
            items = (1..9).map { n ->
                val o = org.json.JSONObject().put("id", "d$n").put("created_at", "2026-12-03T12:0$n:00Z").put("device", "phone")
                if (n % 3 == 0) Api.Item(o.put("kind", "file").put("name", "책$n.epub").put("size", 1234567).put("mime", "application/epub+zip").put("path", "x/$n"))
                else Api.Item(o.put("kind", "text").put("text", "시험 글 $n 번째예요. 조금 긴 글이 어떻게 보이는지 확인하려고 이렇게 길게 씁니다."))
            }
            status = "데모"
            showList()
            return
        }
        if (api.connected) showList() else showConnect()
    }

    private var demo = false

    override fun onResume() {
        super.onResume()
        if (api.connected && !demo) refresh(reconnect = true)
    }

    // ---------- 그리기 도구 ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, sp: Float, bold: Boolean = false, color: Int = ink) = TextView(this).apply {
        text = s; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
    }

    private fun box(): GradientDrawable = GradientDrawable().apply { setColor(paper); setStroke(dp(2), ink); cornerRadius = dp(6).toFloat() }

    /** 테두리 버튼. 누르면 흑백이 뒤집힌다 (전자잉크에서 잘 보이게) */
    private fun button(label: String, filled: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); typeface = Typeface.DEFAULT_BOLD
        val normal = GradientDrawable().apply { setColor(if (filled) ink else paper); setStroke(dp(2), ink); cornerRadius = dp(6).toFloat() }
        val pressed = GradientDrawable().apply { setColor(if (filled) paper else ink); setStroke(dp(2), ink); cornerRadius = dp(6).toFloat() }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()), intArrayOf(if (filled) ink else paper, if (filled) paper else ink)))
        minHeight = dp(52); minimumHeight = dp(52)
        setPadding(dp(14), 0, dp(14), 0)
        if (Build.VERSION.SDK_INT >= 21) stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun lp(w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT, weight: Float = 0f, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) }

    private fun screen(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(paper); setPadding(dp(20), dp(16), dp(20), dp(16)) }
        setContentView(root)
        return root
    }

    private fun header(root: LinearLayout, right: View? = null) {
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("폰 서랍", 26f, bold = true), lp(0, WRAP_CONTENT, 1f))
        if (right != null) head.addView(right)
        root.addView(head)
        // 새 앱이 깔렸는지 바로 알 수 있게 버전을 같이 보여준다
        root.addView(text((if (status.isNotEmpty()) status + "  ·  " else "") + "v" + BuildConfig.VERSION_NAME, 15f, color = gray), lp(top = 4))
        root.addView(View(this).apply { setBackgroundColor(ink) }, lp(h = dp(2), top = 10))
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun hideKeyboard(v: View) = (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)

    private fun bg(work: () -> Unit, done: (Exception?) -> Unit) {
        if (busy) return
        busy = true
        Thread {
            val err = try { work(); null } catch (e: Exception) { e }
            runOnUiThread { busy = false; done(err) }
        }.start()
    }

    private fun why(e: Exception?): String = when {
        e is Api.Fail -> e.message ?: "실패했어요"
        e is javax.net.ssl.SSLException -> "보안 연결을 만들지 못했어요"
        e is java.net.SocketTimeoutException -> "서버가 응답하지 않아요 (시간 초과)"
        e is java.net.UnknownHostException -> "인터넷 연결을 확인해 주세요"
        e is java.io.IOException -> "연결하지 못했어요"
        else -> "실패했어요"
    }

    // ---------- 연결 (6자리 번호) ----------

    /** msg: 지난 시도의 결과(실패 이유). 다시 그려도 남아 있게 인자로 받는다 */
    private fun showConnect(msg: String = "", detail: String = "", pinText: String = "") {
        status = ""
        val root = screen()
        header(root)
        root.addView(text("폰 웹앱에서\n다른 폰 연결 → 6자리 번호로 연결\n을 누르고 나온 번호를 넣어 주세요.", 19f), lp(top = 20))
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 36f); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(ink); hint = "000000"; setHintTextColor(0xFFBBBBBB.toInt())
            letterSpacing(this)
            background = box(); setPadding(dp(10), dp(14), dp(10), dp(14))
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            setText(pinText)
        }
        root.addView(field, lp(top = 20))
        val note = text(msg, 18f, bold = true)
        val more = text(detail, 13f, color = gray)
        lateinit var go: Button
        go = button("연결", filled = true) {
            val pin = field.text.toString().trim()
            if (pin.length != 6) { note.text = "6자리 번호를 넣어 주세요"; return@button }
            hideKeyboard(field)
            // 누르는 즉시 보이게 (전자잉크라 바뀐 게 보여야 기다린다)
            go.isEnabled = false; go.text = "연결 중…"
            note.text = "연결 중… 30초쯤 걸릴 수 있어요"; more.text = ""
            bg({ api.joinByPin(pin) }) { e ->
                if (e == null) { say("서랍에 연결했어요"); showList(); refresh(reconnect = false) }
                else showConnect(why(e), detailOf(e), pin)
            }
        }
        root.addView(go, lp(top = 16))
        root.addView(note, lp(top = 12))
        root.addView(more, lp(top = 4))
        if (pinText.isEmpty()) field.requestFocus()
    }

    /** 원인 한 줄 (찍어서 보내 주면 바로 알 수 있게) */
    private fun detailOf(e: Exception?): String {
        if (e == null) return ""
        var t: Throwable = e
        while (t.cause != null && t.cause !== t) t = t.cause!!
        val top = e.javaClass.simpleName + ": " + (e.message ?: "")
        val root = if (t !== e) " ← " + t.javaClass.simpleName + ": " + (t.message ?: "") else ""
        return (top + root).take(220) + " · Android " + Build.VERSION.RELEASE
    }

    private fun letterSpacing(t: TextView) { if (Build.VERSION.SDK_INT >= 21) t.letterSpacing = 0.2f }

    // ---------- 목록 ----------

    private fun refresh(reconnect: Boolean) {
        status = "불러오는 중…"
        showList()
        bg({
            if (reconnect) api.reconnect()
            items = api.latest()
        }) { e ->
            status = if (e == null) "새로고침 " + SimpleDateFormat("a h:mm", Locale.KOREA).format(Date()) else why(e) + "\n" + detailOf(e)
            if (page * perPage >= items.size) page = 0
            showList()
        }
    }

    private fun showList() {
        val root = screen()
        header(root, button("새로고침") { refresh(reconnect = false) })

        // 크레마는 "남는 공간 나눠 주기(weight)"를 제대로 못 해서 목록이 0 높이가 됐다.
        // 그래서 위에서부터 차례로 쌓는다: 쪽 넘기기 → 글 보내기 · 연결 끊기 → 목록(한 쪽 4개)
        val pages = ((items.size + perPage - 1) / perPage).coerceAtLeast(1)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(button("◀ 이전") { if (page > 0) { page--; showList() } }, lp(0, WRAP_CONTENT, 1f))
        bar.addView(text("${page + 1} / $pages", 18f, bold = true).apply { gravity = Gravity.CENTER }, lp(dp(90)))
        bar.addView(button("다음 ▶") { if (page < pages - 1) { page++; showList() } }, lp(0, WRAP_CONTENT, 1f))
        root.addView(bar, lp(top = 10))
        val bar2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar2.addView(button("글 보내기") { showWrite() }, lp(0, WRAP_CONTENT, 1f))
        bar2.addView(View(this), lp(dp(10), 1))
        bar2.addView(button("연결 끊기") { confirmLeave() }, lp(0, WRAP_CONTENT, 1f))
        root.addView(bar2, lp(top = 10))

        val shown = items.drop(page * perPage).take(perPage)
        if (shown.isEmpty()) root.addView(text(if (status.startsWith("불러")) "" else "서랍이 비어 있어요", 20f), lp(top = 24))
        for (it in shown) {
            // 칸 하나를 만들다 실패해도 빈칸 대신 이유를 글자로 보여준다
            val v = try { card(it) } catch (e: Exception) { text("이 항목을 보여주지 못했어요\n" + detailOf(e), 15f) }
            root.addView(v, lp(top = 10))
        }
    }

    /** 위 머리 · 아래 버튼 줄을 뺀 나머지 높이(px). weight 대신 직접 계산한다 */
    private fun bodyHeight(reserveDp: Int) = (resources.displayMetrics.heightPixels - dp(reserveDp)).coerceAtLeast(dp(200))

    private fun card(it: Api.Item): View {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(); setPadding(dp(14), dp(10), dp(14), dp(10)) }
        val who = if (it.device == api.device) "이 기기" else "다른 기기"
        c.addView(text(who + " · " + whenText(it.at) + if (it.kind == "file") " · " + sizeText(it.size) else "", 14f, color = gray))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (it.kind == "text") {
            c.addView(text(it.text, 19f).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }, lp(top = 4))
            row.addView(button("크게 보기") { showRead(it) }, lp(0, WRAP_CONTENT, 1f))
            row.addView(View(this), lp(dp(8), 1))
            row.addView(button("복사") { copy(it.text) }, lp(0, WRAP_CONTENT, 1f))
        } else {
            c.addView(text(it.name, 19f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, lp(top = 4))
            val f = fileFor(it)
            if (f.exists()) {
                row.addView(button("열기", filled = true) { open(f, it.mime) }, lp(0, WRAP_CONTENT, 1f))
            } else {
                row.addView(button("받기") { save(it) }, lp(0, WRAP_CONTENT, 1f))
            }
        }
        c.addView(row, lp(top = 8))
        return c
    }

    private fun whenText(iso: String): String = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val d = f.parse(iso.take(19))!!
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) == SimpleDateFormat("yyyyMMdd", Locale.US).format(d)
        SimpleDateFormat(if (today) "a h:mm" else "M/d a h:mm", Locale.KOREA).format(d)
    } catch (_: Exception) { "" }

    private fun sizeText(n: Long) = when {
        n < 1024 -> "$n B"
        n < 1048576 -> "${n / 1024} KB"
        else -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
    }

    private fun copy(t: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("폰 서랍", t))
        say("복사했어요")
    }

    // ---------- 파일 받기 · 열기 (다운로드/폰 서랍) ----------

    private fun folder(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "폰 서랍").apply { mkdirs() }

    private fun fileFor(it: Api.Item): File {
        val safe = it.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return File(folder(), safe)
    }

    private fun save(it: Api.Item) {
        val f = fileFor(it)
        status = "받는 중… " + it.name
        showList()
        bg({ api.download(it, f) }) { e ->
            if (e == null) {
                MediaScannerConnection.scanFile(this, arrayOf(f.path), null, null) // 크레마 서재 · 갤러리에 보이게
                status = "받았어요: 다운로드/폰 서랍"
            } else status = why(e)
            showList()
        }
    }

    private fun open(f: File, mime: String) {
        val type = mime.ifEmpty { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*" }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            say("이 파일을 열 앱이 없어요. 다운로드/폰 서랍 폴더에 있어요")
        } catch (_: Exception) {
            say("파일은 다운로드/폰 서랍 폴더에 있어요")
        }
    }

    // ---------- 글 크게 보기 (쪽 넘기기) ----------

    private fun showRead(it: Api.Item) {
        val root = screen()
        header(root, button("목록") { showList() })
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        scroll.addView(text(it.text, 24f).apply { setTextIsSelectable(true); setPadding(0, dp(8), 0, dp(8)) })
        root.addView(scroll, lp(h = bodyHeight(230), top = 8))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(button("◀ 앞쪽") { scroll.scrollTo(0, (scroll.scrollY - scroll.height + dp(40)).coerceAtLeast(0)) }, lp(0, WRAP_CONTENT, 1f))
        bar.addView(View(this), lp(dp(8), 1))
        bar.addView(button("복사") { copy(it.text) }, lp(0, WRAP_CONTENT, 1f))
        bar.addView(View(this), lp(dp(8), 1))
        bar.addView(button("뒤쪽 ▶") { scroll.scrollTo(0, scroll.scrollY + scroll.height - dp(40)) }, lp(0, WRAP_CONTENT, 1f))
        root.addView(bar, lp(top = 10))
    }

    // ---------- 글 보내기 ----------

    private fun showWrite() {
        val root = screen()
        header(root, button("목록") { showList() })
        val field = EditText(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); setTextColor(ink); gravity = Gravity.TOP
            hint = "보낼 글"; setHintTextColor(0xFFBBBBBB.toInt())
            background = box(); setPadding(dp(12), dp(12), dp(12), dp(12))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
        }
        root.addView(FrameLayout(this).apply { addView(field, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }, lp(top = 12))
        root.addView(button("보내기", filled = true) {
            val t = field.text.toString()
            if (t.isBlank()) { say("보낼 글을 써 주세요"); return@button }
            hideKeyboard(field)
            bg({ api.sendText(t) }) { e ->
                if (e == null) { say("보냈어요"); refresh(reconnect = false) } else say(why(e))
            }
        }, lp(top = 12))
        field.requestFocus()
    }

    private fun confirmLeave() {
        AlertDialog.Builder(this)
            .setMessage("이 크레마의 서랍 연결을 끊을까요?\n받아 둔 파일은 그대로 남아요.")
            .setPositiveButton("끊기") { _, _ -> api.leave(); items = emptyList(); page = 0; showConnect() }
            .setNegativeButton("취소", null)
            .show()
    }
}
