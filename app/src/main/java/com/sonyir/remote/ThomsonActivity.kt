package com.sonyir.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.ConsumerIrManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** IR remote for Thomson TVs. Thomson TVs sold in India and elsewhere come from different makers, so several code sets are
 *  built in; "Find my TV" tries each set's power key and keeps the one your TV answers to. Any key can be re-coded by long-press. */
class ThomsonActivity : Activity() {

    private data class CodeSet(val id: String, val name: String, val note: String, val codes: Map<String, IrCode>)

    private fun nx(c: Int) = IrCode(32, 0x7F00, c)          // NEC extended, address 00 7F (SPPL-made Thomson / Kodak / Blaupunkt)
    private fun rca(c: Int) = IrCode(24, 0xF, c)            // RCA, address F (TCL-made Thomson)
    private fun nec(a: Int, c: Int) = IrCode(32, a, c)

    private val sets = listOf(
        CodeSet("sppl", "Set 1 · Thomson / Kodak / Blaupunkt (India)", "NEC 00-7F", mapOf(
            "power" to nx(0x0A), "mute" to nx(0x50), "volup" to nx(0x1E), "voldn" to nx(0x5F), "chup" to nx(0x1F), "chdn" to nx(0x5C),
            "menu" to nx(0x57), "up" to nx(0x5E), "down" to nx(0x56), "left" to nx(0x5B), "right" to nx(0x58), "ok" to nx(0x5A),
            "back" to nx(0x4E), "info" to nx(0x0B), "input" to nx(0x53), "guide" to nx(0x41), "usb" to nx(0x04))),
        CodeSet("tcl", "Set 2 · Thomson (TCL-made)", "RCA F", mapOf(
            "power" to rca(42), "mute" to rca(63), "volup" to rca(47), "voldn" to rca(46), "chup" to rca(45), "chdn" to rca(44),
            "menu" to rca(8), "up" to rca(89), "down" to rca(88), "left" to rca(86), "right" to rca(87), "ok" to rca(244),
            "back" to rca(39), "exit" to rca(6), "info" to rca(60), "input" to rca(163), "guide" to rca(26),
            "red" to rca(0), "green" to rca(232), "yellow" to rca(228), "blue" to rca(216)) +
            (0..9).associate { "n$it" to rca(48 + it) }),
        CodeSet("box", "Set 3 · Android TV (generic NEC 01)", "NEC 01", mapOf(
            "power" to nec(0x01, 0x40), "mute" to nec(0x01, 0x41), "volup" to nec(0x01, 0x18), "voldn" to nec(0x01, 0x10),
            "home" to nec(0x01, 0x11), "back" to nec(0x01, 0x19), "menu" to nec(0x01, 0x4C), "ok" to nec(0x01, 0x13),
            "left" to nec(0x01, 0x51), "right" to nec(0x01, 0x50), "play" to nec(0x01, 0x5A)))
    )

    private val labels = mapOf("power" to "⏻", "mute" to "🔇", "input" to "INPUT", "home" to "⌂ HOME", "back" to "↩ BACK", "menu" to "☰ MENU",
        "exit" to "EXIT", "info" to "INFO", "guide" to "GUIDE", "usb" to "USB", "ok" to "OK", "up" to "▲", "down" to "▼", "left" to "◀", "right" to "▶",
        "volup" to "VOL +", "voldn" to "VOL −", "chup" to "CH +", "chdn" to "CH −", "play" to "▶❚❚", "red" to "", "green" to "", "yellow" to "", "blue" to "")

    private lateinit var prefs: SharedPreferences
    private var ir: ConsumerIrManager? = null
    private val sender = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private val bg = Color.parseColor("#0E1420"); private val keyColor = Color.parseColor("#1E2A3C"); private val accent = Color.parseColor("#E53935")

    private val set: CodeSet get() = sets.firstOrNull { it.id == prefs.getString("set", "sppl") } ?: sets[0]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("thomson", Context.MODE_PRIVATE)
        ir = getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
        window.statusBarColor = bg; window.navigationBarColor = bg
        setContentView(build())
        if (!prefs.getBoolean("found", false)) handler.postDelayed({ findTv() }, 400)
    }
    override fun onDestroy() { sender.shutdown(); super.onDestroy() }

    private fun codeFor(k: String): IrCode? = IrCode.parse(prefs.getString("${set.id}_$k", null)) ?: set.codes[k]

    private fun send(code: IrCode) {
        val m = ir
        if (m == null || !m.hasIrEmitter()) { toast("This phone's IR blaster isn't available"); return }
        val pat = IrEncoder.pattern(code); val f = IrEncoder.carrier(code)
        sender.execute { try { m.transmit(f, pat) } catch (e: Exception) { handler.post { toast("IR error: ${e.message}") } } }
    }
    private fun press(k: String, v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val c = codeFor(k) ?: run { toast("This key has no code in ${set.name.substringBefore(" ·")}. Long-press to set one, or try another set."); return }
        send(c)
    }

    /* ---------------- Find my TV ---------------- */
    private fun findTv(i: Int = 0) {
        if (i >= sets.size) {
            AlertDialog.Builder(this).setTitle("No set matched").setMessage("Your TV didn't react to any built-in set. Make sure the phone's IR blaster (top edge) points at the TV within 3–4 m, then try again. You can also long-press any key to enter a code.")
                .setPositiveButton("Try again") { _, _ -> findTv(0) }.setNegativeButton("Close", null).show(); return
        }
        val s = sets[i]; s.codes["power"]?.let { send(it) }
        AlertDialog.Builder(this).setTitle("Find my TV  (${i + 1}/${sets.size})")
            .setMessage("Point the top of the phone at the TV.\n\nSent POWER using ${s.name}.\n\nDid the TV turn off (or on)?")
            .setPositiveButton("Yes, it worked") { _, _ -> prefs.edit().putString("set", s.id).putBoolean("found", true).apply(); updateStatus(); toast("Saved: ${s.name}. Press POWER again to turn the TV back on.") }
            .setNeutralButton("Send again") { _, _ -> findTv(i) }
            .setNegativeButton("No, next") { _, _ -> findTv(i + 1) }
            .setCancelable(false).show()
    }

    /* ---------------- custom code per key ---------------- */
    private fun editKey(k: String) {
        val cur = codeFor(k)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun field(h: String, v: String) = EditText(this).apply { hint = h; setText(v); inputType = InputType.TYPE_CLASS_TEXT; box.addView(this) }
        val proto = field("Protocol: NEC or RCA", if (cur?.isRca == true) "RCA" else "NEC")
        val addr = field("Address (hex) e.g. 7F00", cur?.let { "%X".format(it.address) } ?: "")
        val cmd = field("Command (hex) e.g. 0A", cur?.let { "%02X".format(it.command) } ?: "")
        AlertDialog.Builder(this).setTitle("Code for ${labels[k] ?: k}").setView(box)
            .setPositiveButton("Save & test") { _, _ ->
                val a = addr.text.toString().trim().toIntOrNull(16); val c = cmd.text.toString().trim().toIntOrNull(16)
                if (a == null || c == null) { toast("Enter hex numbers"); return@setPositiveButton }
                val code = IrCode(if (proto.text.toString().trim().uppercase().startsWith("R")) 24 else 32, a, c)
                prefs.edit().putString("${set.id}_$k", code.serialize()).apply(); send(code); toast("Saved for this key")
            }
            .setNeutralButton("Reset") { _, _ -> prefs.edit().remove("${set.id}_$k").apply(); toast("Back to the built-in code") }
            .setNegativeButton("Cancel", null).show()
    }

    /* ---------------- UI ---------------- */
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun pill(color: Int, r: Int) = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }, null)
    private fun key(k: String, text: String = labels[k] ?: k, color: Int = keyColor, size: Float = 16f, r: Int = 16, repeat: Boolean = false): Button =
        Button(this).apply {
            this.text = text; isAllCaps = false; setTextColor(Color.WHITE); textSize = size; typeface = Typeface.DEFAULT_BOLD; background = pill(color, r); stateListAnimator = null
            setOnLongClickListener { editKey(k); true }
            if (!repeat) setOnClickListener { press(k, it) } else {
                var held = false
                val tick = object : Runnable { override fun run() { if (held) { codeFor(k)?.let { send(it) }; handler.postDelayed(this, 180) } } }
                setOnTouchListener { v, e -> when (e.action) {
                    MotionEvent.ACTION_DOWN -> { press(k, v); held = true; handler.postDelayed(tick, 450) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { held = false; handler.removeCallbacks(tick) } }; false }
            }
        }
    private fun row(vararg v: View, h: Int = 60) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, dp(h), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }) }
    }
    private fun spacer() = View(this)
    private fun text(t: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER; if (bold) typeface = Typeface.DEFAULT_BOLD }

    private fun updateStatus() { status.text = "${set.name}  ·  ${set.note}\nTap to change · long-press any key to set its code" }

    private fun build(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(18), dp(14), dp(24)); setBackgroundColor(bg) }
        col.addView(text("THOMSON TV", 22f, Color.WHITE, true))
        status = text("", 12f, Color.parseColor("#9FB0C3")).apply { setPadding(0, dp(6), 0, dp(6)); setOnClickListener { chooseSet() } }
        updateStatus(); col.addView(status)
        val find = Button(this).apply { text = "🔍  Find my TV"; isAllCaps = false; setTextColor(Color.WHITE); background = pill(Color.parseColor("#2E6BEA"), 22); setOnClickListener { findTv(0) } }
        col.addView(row(find, h = 48))
        col.addView(row(key("power", color = accent, size = 22f, r = 30), key("input"), key("mute", size = 20f)))
        col.addView(row(key("home"), key("back"), key("menu")))
        // d-pad
        col.addView(row(spacer(), key("up", r = 30, repeat = true), spacer(), h = 64))
        col.addView(row(key("left", r = 30, repeat = true), key("ok", color = Color.parseColor("#3A4A63"), size = 18f, r = 34), key("right", r = 30, repeat = true), h = 64))
        col.addView(row(spacer(), key("down", r = 30, repeat = true), spacer(), h = 64))
        col.addView(row(key("volup", repeat = true), key("info"), key("chup")))
        col.addView(row(key("voldn", repeat = true), key("exit"), key("chdn")))
        col.addView(row(key("guide"), key("usb"), key("play")))
        col.addView(row(key("red", "", Color.parseColor("#C62828")), key("green", "", Color.parseColor("#2E7D32")), key("yellow", "", Color.parseColor("#F9A825")), key("blue", "", Color.parseColor("#1565C0")), h = 40))
        for (r in listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9))) col.addView(row(*r.map { key("n$it", "$it") }.toTypedArray(), h = 52))
        col.addView(row(spacer(), key("n0", "0"), spacer(), h = 52))
        col.addView(text("For Google TV / Android TV you can also use the Google TV app's Wi-Fi remote.", 11f, Color.parseColor("#6F8099")).apply { setPadding(0, dp(12), 0, 0) })
        return ScrollView(this).apply { setBackgroundColor(bg); addView(col) }
    }

    private fun chooseSet() {
        AlertDialog.Builder(this).setTitle("Code set").setItems(sets.map { it.name }.toTypedArray()) { _, i ->
            prefs.edit().putString("set", sets[i].id).apply(); updateStatus() }.show()
    }
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
