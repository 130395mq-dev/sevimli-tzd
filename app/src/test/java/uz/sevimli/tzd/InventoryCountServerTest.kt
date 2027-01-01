package uz.sevimli.tzd

import android.content.Intent
import android.os.Looper
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as Env
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sanoq ekrani HAQIQIY ERP serveri bilan (lokal sinov bazasi).
 *
 *   ERP_URL=http://127.0.0.1:8765 ERP_TOKEN=… ERP_INV=<sanoq id> gradle testDebugUnitTest
 *
 * O'zgaruvchilar berilmasa o'tkazib yuboriladi.
 */
@RunWith(RobolectricTestRunner::class)
@Env(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h640dp")
class InventoryCountServerTest {

    private val url = System.getenv("ERP_URL") ?: ""
    private val token = System.getenv("ERP_TOKEN") ?: ""
    private val inv = System.getenv("ERP_INV") ?: ""

    @Before fun setUp() {
        assumeTrue(url.isNotEmpty())
        // Ilova faqat https manzilni qabul qiladi — testda sozlama to'g'ridan-to'g'ri yoziladi
        val ctx = RuntimeEnvironment.getApplication()
        val m = Config::class.java.getDeclaredMethod("prefs", android.content.Context::class.java)
        m.isAccessible = true
        (m.invoke(Config, ctx) as android.content.SharedPreferences).edit()
            .putString("base_url", url).putString("device_token", token)
            .putString("device_hw_id", "robolectric").commit()
    }

    private fun wait(what: String, sec: Int = 60, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + sec * 1000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ok()) return
            assertTrue("kutildi: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    private fun open(): InventoryCountActivity {
        val i = Intent().putExtra("inventory_id", inv).putExtra("inventory_name", "Sinov")
        val a = Robolectric.buildActivity(InventoryCountActivity::class.java, i).setup().get()
        wait("ro'yxat") { a.findViewById<android.view.View>(R.id.btnConfirm).isEnabled }
        return a
    }

    private fun rows(a: InventoryCountActivity) = a.findViewById<RecyclerView>(R.id.list).adapter!!.itemCount

    /** Shtrix-kod skanerlab, son kiritib, tasdiqlash. */
    private fun scan(a: InventoryCountActivity, code: String, qty: String) {
        val m = InventoryCountActivity::class.java.getDeclaredMethod("onScan", String::class.java)
        m.isAccessible = true
        m.invoke(a, code)
        wait("miqdor oynasi $code") { dialog()?.findViewById<EditText>(R.id.qInput) != null }
        val d = dialog()!!
        d.findViewById<EditText>(R.id.qInput)!!.setText(qty)
        d.findViewById<android.view.View>(R.id.btnOk)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dialog() = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        ?.takeIf { it.isShowing } as? android.app.AlertDialog

    private fun title(): String = dialog()?.let { shadowOf(it).title?.toString() } ?: ""

    /** "Saqlash" -> tasdiq -> server javobi. Oxirgi oyna matnini qaytaradi. */
    private fun save(a: InventoryCountActivity): String {
        a.findViewById<android.view.View>(R.id.btnConfirm).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        dialog()!!.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        wait("saqlandi", 120) {
            title() in listOf(a.getString(R.string.saved_ok), a.getString(R.string.not_saved))
        }
        val title = title()
        dialog()!!.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("ekran yopilmadi", title != a.getString(R.string.saved_ok) || a.isFinishing)
        return title
    }

    /** Hujjatdagi sonlar: tovar id -> son. */
    private fun inDoc(): Map<String, Double> {
        val out = HashMap<String, Double>()
        var offset = 0
        while (true) {
            val c = URL("$url/api/tzd/inventory-detail?id=$inv&offset=$offset&limit=1000").openConnection() as HttpURLConnection
            c.setRequestProperty("X-Device-Token", token); c.setRequestProperty("X-Device-Id", "robolectric")
            val j = JSONObject(c.inputStream.bufferedReader().readText())
            val p = j.getJSONArray("positions")
            for (i in 0 until p.length()) p.getJSONObject(i).let { out[it.getString("product_moysklad_id")] = it.getDouble("counted_qty") }
            offset = j.optInt("next_offset"); if (offset == 0) return out
        }
    }

    @Test fun `katta sanoq - uch joyda sanash, qayta kirish, mingdan kop tovar`() {
        var t = System.currentTimeMillis()
        fun lap(s: String) { val n = System.currentTimeMillis(); println("VAQT $s: ${n - t} ms"); t = n }
        val total = inDoc().size
        lap("server: hamma sahifa ($total qator)")

        // 1. Birinchi kirish: hamma tovar ko'rinadi; bitta tovar 3 joyda sanaladi
        var a = open(); lap("hujjat ochildi")
        assertEquals(total, rows(a))
        scan(a, "KATTA-5", "10"); scan(a, "KATTA-5", "4"); scan(a, "KATTA-5", "2")
        scan(a, "KATTA-9000", "7")
        lap("4 ta skan")
        assertEquals(a.getString(R.string.saved_ok), save(a)); lap("saqlash")
        val ids = byName()
        assertEquals(16.0, inDoc()[ids["5"]]!!, 0.0)

        // 2. O'sha hujjatga qayta kirib, tepadagi javonda yana sanaladi — ustiga qo'shiladi
        a = open(); lap("qayta ochildi")
        assertEquals(total, rows(a))
        scan(a, "KATTA-5", "3")
        assertEquals(a.getString(R.string.saved_ok), save(a))
        assertEquals(19.0, inDoc()[ids["5"]]!!, 0.0)
        assertEquals(7.0, inDoc()[ids["9000"]]!!, 0.0)
        lap("ikkinchi sanoq")

        // 3. 1000 dan ko'p tovar sanaldi; ilova o'chib qayta ochildi; saqlandi
        a = open(); lap("uchinchi ochilish")
        val f = InventoryCountActivity::class.java.getDeclaredField("items"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val items = f.get(a) as MutableList<InventoryCountActivity.InvItem>
        for (it2 in items.filter { it.counted == 0.0 }.take(2500)) { it2.added = 1.0; it2.touched = true }
        t = System.currentTimeMillis()
        scan(a, "KATTA-5", "1"); lap("2500 sanalgandan keyingi skan")
        val ctl = InventoryCountActivity::class.java.getDeclaredMethod("onPause"); ctl.isAccessible = true
        ctl.invoke(a); a.finish()
        t = System.currentTimeMillis()
        a = open(); lap("qoralama bilan qayta ochilish")
        assertEquals(a.getString(R.string.saved_ok), save(a)); lap("2501 tovarni saqlash")
        val doc = inDoc()
        assertEquals(20.0, doc[ids["5"]]!!, 0.0)
        assertEquals(2500, doc.values.count { it == 1.0 })

        // 4. Hammasi yozilgach qoralama va kutayotgan so'rov qolmaydi: qayta kirilsa yana qo'shilmaydi
        a = open()
        assertEquals(0, (f.get(a) as List<*>).count { (it as InventoryCountActivity.InvItem).added > 0 })
    }

    private fun byName(): Map<String, String> {
        val c = URL("$url/api/tzd/inventory-detail?id=$inv&offset=0&limit=1").openConnection() as HttpURLConnection
        c.setRequestProperty("X-Device-Token", token); c.setRequestProperty("X-Device-Id", "robolectric")
        val first = JSONObject(c.inputStream.bufferedReader().readText()).getJSONArray("positions").getJSONObject(0)
        // Tovarlar ketma-ket yaratilgan: «Katta 1» birinchi qator
        val base = first.getString("product_moysklad_id").toLong() - 1
        return mapOf("5" to "${base + 5}", "9000" to "${base + 9000}")
    }
}
