package ua.svitlo.brovary

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

// Дані та розрахунок графіка відключень.
object Data {
    const val URL_JSON = "https://raw.githubusercontent.com/SergLviv/svitlo-brovary/main/schedule.json"
    val QUEUES = listOf("1.1", "1.2", "2.1", "2.2", "3.1", "3.2", "4.1", "4.2", "5.1", "5.2", "6.1", "6.2")
    val ZONE: ZoneId = ZoneId.of("Europe/Kyiv")

    private fun prefs(c: Context) = c.getSharedPreferences("svitlo", Context.MODE_PRIVATE)

    fun queue(c: Context): String = prefs(c).getString("q", "5.1") ?: "5.1"

    fun setQueue(c: Context, q: String) {
        prefs(c).edit().putString("q", q).apply()
    }

    fun hasData(c: Context): Boolean = prefs(c).getString("json", null) != null

    fun stale(c: Context): Boolean =
        System.currentTimeMillis() - prefs(c).getLong("fetched", 0L) > 30 * 60_000L

    fun fetch(c: Context): Boolean {
        return try {
            val conn = URL(URL_JSON).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            JSONObject(text).getJSONObject("queues")
            prefs(c).edit().putString("json", text).putLong("fetched", System.currentTimeMillis()).apply()
            true
        } catch (e: Exception) {
            false
        }
    }

    // Відключення вчора, сьогодні й завтра як пари [початок, кінець] у мілісекундах, злиті на межі доби.
    fun intervals(c: Context): List<LongArray> {
        val json = prefs(c).getString("json", null) ?: return emptyList()
        val days = try {
            JSONObject(json).getJSONObject("queues").optJSONObject(queue(c))
        } catch (e: Exception) {
            null
        }
        if (days == null) return emptyList()
        val today = LocalDate.now(ZONE)
        val out = ArrayList<LongArray>()
        for (d in -1..1) {
            val date = today.plusDays(d.toLong())
            val arr = days.optJSONArray(date.toString()) ?: continue
            val start = date.atStartOfDay(ZONE).toInstant().toEpochMilli()
            for (i in 0 until arr.length()) {
                val pr = arr.getJSONArray(i)
                out.add(longArrayOf(start + pr.getLong(0) * 60_000L, start + pr.getLong(1) * 60_000L))
            }
        }
        out.sortBy { it[0] }
        val merged = ArrayList<LongArray>()
        for (iv in out) {
            if (merged.isNotEmpty() && iv[0] <= merged.last()[1]) {
                if (iv[1] > merged.last()[1]) merged.last()[1] = iv[1]
            } else {
                merged.add(iv)
            }
        }
        return merged
    }
}

// Малювання віджета.
object Render {
    private val AMBER = 0xFFDFA93C.toInt()
    private val DARK = 0xFF12141A.toInt()
    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun all(c: Context) {
        val m = AppWidgetManager.getInstance(c)
        for (id in m.getAppWidgetIds(ComponentName(c, SvitloWidget::class.java))) one(c, m, id)
    }

    private fun hhmm(ms: Long): String = HHMM.format(Instant.ofEpochMilli(ms).atZone(Data.ZONE))

    private val QIDS = intArrayOf(R.id.q1, R.id.q2, R.id.q3, R.id.q4, R.id.q5, R.id.q6, R.id.q7, R.id.q8, R.id.q9, R.id.q10, R.id.q11, R.id.q12)
    private val RIDS = intArrayOf(R.id.r1, R.id.r2, R.id.r3, R.id.r4)

    private fun dur(min: Long): String {
        val h = min / 60
        val r = min % 60
        return if (h > 0) h.toString() + " г" + (if (r > 0) " $r хв" else "") else "$r хв"
    }

    fun one(c: Context, m: AppWidgetManager, id: Int) {
        val dens = c.resources.displayMetrics.density
        val opt = m.getAppWidgetOptions(id)
        val wDp = opt.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
        val hDp = opt.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60)
        val now = System.currentTimeMillis()
        val ivs = Data.intervals(c)
        val cur = ivs.firstOrNull { now >= it[0] && now < it[1] }
        val on = cur == null
        val nextIv: LongArray? = cur ?: ivs.firstOrNull { it[0] > now }
        val next: Long? = if (cur != null) cur[1] else nextIv?.get(0)
        val has = Data.hasData(c)
        val q = Data.queue(c)

        val line: String = if (!has) {
            "Немає даних"
        } else if (next == null) {
            "Відключень немає"
        } else {
            val left = ((next - now) / 60_000L).toInt()
            val leftText = if (left >= 60) (left / 60).toString() + ":" + String.format("%02d", left % 60) else "$left хв"
            val word = if (wDp >= 300 || hDp >= 110) (if (on) "Вимк. " else "Увімк. ") else ""
            word + hhmm(next) + " за " + leftText
        }

        val layout = if (wDp < 250) R.layout.widget_small
        else if (hDp >= 260) R.layout.widget_large
        else if (hDp >= 150) R.layout.widget_wide
        else R.layout.widget
        val v = RemoteViews(c.packageName, layout)
        v.setInt(R.id.root, "setBackgroundResource", if (on) R.drawable.bg_on else R.drawable.bg_off)
        v.setImageViewBitmap(R.id.bulb, bulb(on))
        val padDp = when (layout) {
            R.layout.widget_small -> 24
            R.layout.widget_wide -> 24 + 20
            R.layout.widget_large -> 24
            else -> 24 + 52 + 8
        }
        val barW = ((wDp - padDp) * dens).toInt().coerceIn(200, 1400)
        v.setImageViewBitmap(R.id.bar, bar(ivs, barW, (28 * dens).toInt(), now, dens))
        v.setTextViewText(R.id.title, if (on) "Світло є" else "Світла немає")
        if (layout == R.layout.widget) v.setViewVisibility(R.id.title, if (hDp >= 110) View.VISIBLE else View.GONE)
        if (layout == R.layout.widget_small) {
            v.setViewVisibility(R.id.bar, if (hDp >= 150) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.line, if (hDp >= 110) View.VISIBLE else View.GONE)
        }
        v.setTextViewText(R.id.line, line)
        v.setTextViewText(R.id.queue, if (layout == R.layout.widget_large || layout == R.layout.widget_wide) (if (wDp >= 330) "Черга $q" else q) else q)
        v.setOnClickPendingIntent(R.id.queue, SvitloWidget.broadcast(c, SvitloWidget.ACTION_NEXTQ, 1))
        v.setOnClickPendingIntent(R.id.refresh, SvitloWidget.broadcast(c, SvitloWidget.ACTION_REFRESH, 2))
        v.setOnClickPendingIntent(
            R.id.bulb,
            PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        )

        if (layout == R.layout.widget_wide) {
            v.setTextViewText(R.id.pill, if (nextIv != null) hhmm(nextIv[0]) + "–" + hhmm(nextIv[1]) else "Відключень немає")
        }

        if (layout == R.layout.widget_large) {
            val today = LocalDate.now(Data.ZONE)
            val ds = today.atStartOfDay(Data.ZONE).toInstant().toEpochMilli()
            val de = today.plusDays(1).atStartOfDay(Data.ZONE).toInstant().toEpochMilli()
            val list = ivs.filter { it[1] > ds && it[0] < de }
            var total = 0L
            for (iv in list) total += (minOf(iv[1], de) - maxOf(iv[0], ds)) / 60_000L
            for (k in RIDS.indices) {
                val rid = RIDS[k]
                if (k < list.size) {
                    val iv = list[k]
                    val a = maxOf(iv[0], ds)
                    val b = minOf(iv[1], de)
                    val endText = if (b >= de) "24:00" else hhmm(b)
                    val active = now >= iv[0] && now < iv[1]
                    v.setTextViewText(rid, (if (active) "● " else "○ ") + hhmm(a) + "–" + endText + "    " + dur((b - a) / 60_000L))
                    v.setTextColor(rid, if (iv[1] <= now) 0x80FFFFFF.toInt() else 0xFFFFFFFF.toInt())
                    v.setViewVisibility(rid, View.VISIBLE)
                } else if (k == 0) {
                    v.setTextViewText(rid, if (has) "Сьогодні відключень немає" else "Дані ще не завантажені")
                    v.setTextColor(rid, 0xB3FFFFFF.toInt())
                    v.setViewVisibility(rid, View.VISIBLE)
                } else {
                    v.setViewVisibility(rid, View.GONE)
                }
            }
            v.setTextViewText(R.id.sum, if (has) "Без світла: " + dur(total) + "  ·  зі світлом: " + dur(24 * 60 - total) else "")
            for (k in QIDS.indices) {
                val qq = Data.QUEUES[k]
                val sel = qq == q
                v.setTextViewText(QIDS[k], qq)
                v.setInt(QIDS[k], "setBackgroundResource", if (sel) R.drawable.grid_sel else R.drawable.grid_btn)
                v.setTextColor(QIDS[k], if (sel) 0xFF3A2A00.toInt() else 0xFFFFFFFF.toInt())
                v.setOnClickPendingIntent(QIDS[k], SvitloWidget.broadcastQ(c, qq, 10 + k))
            }
        }
        m.updateAppWidget(id, v)
    }

    private fun bulb(on: Boolean): Bitmap {
        val s = 120
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val k = s / 100f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (on) {
            p.color = 0xFFFFD66B.toInt()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4f * k
            p.strokeCap = Paint.Cap.ROUND
            for (deg in intArrayOf(210, 240, 270, 300, 330)) {
                val a = Math.toRadians(deg.toDouble())
                val cx = 50f * k
                val cy = 40f * k
                cv.drawLine(
                    cx + (34 * Math.cos(a)).toFloat() * k, cy + (34 * Math.sin(a)).toFloat() * k,
                    cx + (44 * Math.cos(a)).toFloat() * k, cy + (44 * Math.sin(a)).toFloat() * k, p
                )
            }
        }
        p.style = Paint.Style.FILL
        p.color = if (on) 0xFFFFD66B.toInt() else 0xFF3A4156.toInt()
        cv.drawCircle(50f * k, 42f * k, 26f * k, p)
        cv.drawRoundRect(RectF(38f * k, 58f * k, 62f * k, 76f * k), 6f * k, 6f * k, p)
        p.color = if (on) 0xFFD8DCE6.toInt() else 0xFF5A6275.toInt()
        cv.drawRoundRect(RectF(40f * k, 78f * k, 60f * k, 84f * k), 3f * k, 3f * k, p)
        cv.drawRoundRect(RectF(43f * k, 86f * k, 57f * k, 92f * k), 3f * k, 3f * k, p)
        return bmp
    }

    // Смуга доби: бурштин це світло, темні блоки це відключення, біла мітка це зараз.
    private fun bar(ivs: List<LongArray>, w: Int, h: Int, now: Long, dens: Float): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val today = LocalDate.now(Data.ZONE)
        val ds = today.atStartOfDay(Data.ZONE).toInstant().toEpochMilli()
        val de = today.plusDays(1).atStartOfDay(Data.ZONE).toInstant().toEpochMilli()
        val len = (de - ds).toFloat()
        val top = h * 0.2f
        val bottom = h * 0.8f
        val r = (bottom - top) / 2f
        val wf = w.toFloat()
        val path = Path()
        path.addRoundRect(RectF(0f, top, wf, bottom), r, r, Path.Direction.CW)
        cv.save()
        cv.clipPath(path)
        p.color = AMBER
        cv.drawRect(0f, top, wf, bottom, p)
        p.color = DARK
        for (iv in ivs) {
            val a = maxOf(iv[0], ds)
            val b = minOf(iv[1], de)
            if (b > a) cv.drawRect((a - ds) / len * wf, top, (b - ds) / len * wf, bottom, p)
        }
        cv.restore()
        val half = 3f * dens
        val x = ((now - ds) / len * wf).coerceIn(half, wf - half)
        p.color = 0xFFFFFFFF.toInt()
        cv.drawRoundRect(RectF(x - half, 0f, x + half, h.toFloat()), half, half, p)
        return bmp
    }
}

class SvitloWidget : AppWidgetProvider() {
    companion object {
        const val ACTION_REFRESH = "ua.svitlo.brovary.REFRESH"
        const val ACTION_NEXTQ = "ua.svitlo.brovary.NEXTQ"
        const val ACTION_TICK = "ua.svitlo.brovary.TICK"
        const val ACTION_SETQ = "ua.svitlo.brovary.SETQ"

        fun broadcastQ(c: Context, q: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                c, code, Intent(c, SvitloWidget::class.java).setAction(ACTION_SETQ).putExtra("q", q),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

        fun broadcast(c: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                c, code, Intent(c, SvitloWidget::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

        fun schedule(c: Context) {
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.set(AlarmManager.RTC, System.currentTimeMillis() + 15 * 60_000L, broadcast(c, ACTION_TICK, 4))
        }
    }

    override fun onEnabled(context: Context) {
        schedule(context)
    }

    override fun onDisabled(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(broadcast(context, ACTION_TICK, 4))
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh(context, false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        Render.all(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> refresh(context, true)
            ACTION_NEXTQ -> {
                val i = Data.QUEUES.indexOf(Data.queue(context))
                Data.setQueue(context, Data.QUEUES[(i + 1) % Data.QUEUES.size])
                Render.all(context)
            }
            ACTION_SETQ -> {
                val q = intent.getStringExtra("q")
                if (q != null && Data.QUEUES.contains(q)) Data.setQueue(context, q)
                Render.all(context)
            }
            ACTION_TICK -> {
                schedule(context)
                refresh(context, false)
            }
            else -> super.onReceive(context, intent)
        }
    }

    private fun refresh(context: Context, force: Boolean) {
        val app = context.applicationContext
        Render.all(app)
        val pending = goAsync()
        thread {
            try {
                if (force || Data.stale(app) || !Data.hasData(app)) Data.fetch(app)
                Render.all(app)
            } finally {
                pending.finish()
            }
        }
    }
}

// Екран вибору черги: відкривається тапом по лампочці.
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(48, 96, 48, 48)
        val head = TextView(this)
        head.text = "Оберіть чергу відключень (Бровари)"
        head.textSize = 20f
        root.addView(head)
        val current = Data.queue(this)
        for (row in Data.QUEUES.chunked(3)) {
            val r = LinearLayout(this)
            for (q in row) {
                val btn = Button(this)
                btn.text = if (q == current) "● $q" else q
                btn.setOnClickListener {
                    Data.setQueue(this, q)
                    sendBroadcast(Intent(this, SvitloWidget::class.java).setAction(SvitloWidget.ACTION_TICK))
                    finish()
                }
                r.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            root.addView(r)
        }
        val hint = TextView(this)
        hint.text = "Потім додайте віджет «Світло Бровари» на головний екран: утримуйте порожнє місце, Віджети."
        hint.setPadding(0, 48, 0, 0)
        root.addView(hint)
        setContentView(root)
    }
}
