package il.family.hub

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import il.family.hub.data.AppDb
import il.family.hub.sched.buildDay
import il.family.hub.sched.hm
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

/**
 * Notifications on the TV that show over any app (Netflix, live TV…), also when the family app is closed:
 * chat messages, new tasks, calls ("אבא קורא למיה") and rides that are about to start.
 * Needs the TV's one-time "display over other apps" permission; while the family screen itself is open,
 * its own pop-up shows the message instead.
 */
object TvOverlay {
    const val TEAL = 0xFF6FD3C7.toInt()
    const val AMBER = 0xFFF2C46D.toInt()
    const val WHITE = 0xFFF1F3F6.toInt()
    private val main = Handler(Looper.getMainLooper())
    private var current: View? = null

    fun allowed(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    /** Opens the TV's permission screen; returns a line to show (where to find it when the TV has no such screen). */
    fun requestPermission(ctx: Context): String {
        val pkg = Uri.parse("package:${ctx.packageName}")
        for (i in listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg), Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))) {
            try {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return "אשרו \"משפחה\" במסך שנפתח וחזרו לכאן"
            } catch (_: Exception) { }
        }
        return "בטלוויזיה הזו מאשרים כך: הגדרות ← אפליקציות ← גישה מיוחדת לאפליקציות ← הצגה מעל אפליקציות אחרות ← משפחה"
    }

    private fun px(ctx: Context, dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics).toInt()

    private class Item(val icon: String, val title: String, val text: String, val accent: Int, val ms: Long)
    private val queue = ArrayDeque<Item>()

    /** Shows a notification in the top corner for [ms]; others wait their turn (a call goes first). */
    fun show(ctx: Context, icon: String, title: String, text: String, accent: Int, ms: Long = 4_000) {
        val app = ctx.applicationContext
        if (!allowed(app)) return
        main.post {
            val item = Item(icon, title, text, accent, ms)
            if (icon == "📣") queue.addFirst(item) else queue.addLast(item)
            if (current == null) next(app)
        }
    }

    private fun next(app: Context) {
        val item = queue.removeFirstOrNull() ?: return
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        val v = view(app, item.icon, item.title, item.text, item.accent)
        val lp = WindowManager.LayoutParams(
            px(app, 460f), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            x = px(app, 48f)
            y = px(app, 27f)
        }
        try {
            wm.addView(v, lp)
            current = v
        } catch (_: Exception) {
            current = null
            return
        }
        main.postDelayed({
            try { wm.removeView(v) } catch (_: Exception) { }
            current = null
            main.postDelayed({ next(app) }, 600)
        }, item.ms)
    }

    private fun view(ctx: Context, icon: String, title: String, text: String, accent: Int): View {
        fun tv(t: String, sp: Float, color: Int, bold: Boolean, lines: Int) = TextView(ctx).apply {
            this.text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            maxLines = lines
            ellipsize = android.text.TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_RTL
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            val p = px(ctx, 18f)
            setPadding(p, px(ctx, 14f), p, px(ctx, 14f))
            background = GradientDrawable().apply {
                cornerRadius = px(ctx, 20f).toFloat()
                setColor(0xF21A212C.toInt())
                setStroke(px(ctx, 2f), accent)
            }
            addView(tv(icon, 26f, WHITE, false, 1), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = px(ctx, 14f)
            })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv(title, 20f, if (accent == AMBER) AMBER else WHITE, true, 2))
                if (text.isNotBlank()) addView(tv(text, 16f, 0xFFC9D0DA.toInt(), false, 3))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** A chat message, task or call reached the TV (by push or by the background check). */
    fun onChat(ctx: Context, m: ChatMsg) {
        if (m.kind == "call") playParentCall(ctx.applicationContext, m)
        if (Live.visible) return // the family screen is open: its own pop-up shows it
        when (m.kind) {
            "msg" -> show(ctx, "💬", m.from.ifBlank { "משפחה" }, m.text, TEAL)
            "task" -> show(ctx, "📌", "משימה חדשה מ${m.from}", m.text + if (m.to.isNotEmpty()) " · ל${m.to.joinToString(", ")}" else " · מי לוקח?", AMBER)
            "call" -> show(ctx, "📣", "${m.from} קורא/ת ל${m.to.joinToString(", ")}", m.text, WHITE, 4_000)
        }
    }

    /** A parent's call (hold-to-talk) is heard on the TV at once, whatever is on the screen; other calls only show. */
    private fun playParentCall(app: Context, m: ChatMsg) {
        bgScope.launch {
            val (file, parent) = Intercom.callInfo(app, m.id)
            if (parent && file != null) Intercom.playAndWait(file)
        }
    }

    /** Rides in the next 20 minutes, each shown once (called by the background check every 15 minutes). */
    suspend fun rideCheck(ctx: Context) {
        if (!allowed(ctx)) return
        val db = AppDb.get(ctx)
        val today = LocalDate.now().toEpochDay()
        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        val members = db.members().everything()
        Places.load(ctx)
        val board = buildDay(today, db.activities().everything(), db.sessions().everything(), members.map { it.name to it.role }, Places.book.value.school)
        val p = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
        val seen = p.getString("tv_rides_shown", "").orEmpty().split(',').filter { it.isNotBlank() }
        try { Routes.refresh(ctx, today, board.rides, now) } catch (_: Exception) { }
        // With a drive time: when it is time to leave; otherwise shortly before the ride.
        val due = board.rides.filter { r ->
            val l = Routes.leave(today, r)
            r.driver != il.family.hub.sched.NONE && "$today:${r.key}" !in seen &&
                (if (l != null) l.leaveMin - now in 0..10 else r.time - now in 1..20)
        }
        for (r in due.take(2)) {
            val open = r.driver.isBlank()
            val what = (if (r.pickup) "איסוף ${r.who} מ" else "הבאה של ${r.who} ל") + r.title
            val l = Routes.leave(today, r)
            show(
                ctx, "🚗", if (l != null) "לצאת ב-${hm(l.leaveMin)}: $what" else "בעוד ${r.time - now} דקות: $what",
                when {
                    open -> "עוד אין מי שלוקח"
                    r.driver == il.family.hub.sched.ALONE -> "לבד"
                    l != null -> "${r.driver} · ${l.travelMin} דק׳ נסיעה · ${hm(r.time)}"
                    else -> "${r.driver} · ${hm(r.time)}"
                },
                if (open) AMBER else TEAL, 4_000
            )
        }
        if (due.isNotEmpty()) p.edit().putString("tv_rides_shown", (seen + due.map { "$today:${it.key}" }).takeLast(60).joinToString(",")).apply()
    }
}
