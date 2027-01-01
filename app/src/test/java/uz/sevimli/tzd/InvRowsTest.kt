package uz.sevimli.tzd

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class InvRowsTest {

    /** Serverdagi hujjat; `onPage` — sahifa so'ralganda hujjat o'zgarishi mumkin. */
    private class Doc(var ids: List<Int>, var updated: String = "v1") {
        var calls = 0
        var onPage: (Doc) -> Unit = {}
        fun get(offset: Int, limit: Int): ApiResult {
            calls++
            onPage(this)
            val page = ids.drop(offset).take(limit)
            val next = offset + page.size
            return ApiResult.Success(JSONObject().apply {
                put("total", ids.size); put("updated", updated)
                put("next_offset", if (next < ids.size) next else 0)
                put("positions", JSONArray(page.map {
                    JSONObject().put("product_moysklad_id", "$it") }))
            })
        }
    }

    private fun load(d: Doc) = InvRows.load(d::get, changed = "o'zgardi", pause = {})
    private fun ids(r: InvRows.Result) = r.rows.map { it.getString("product_moysklad_id").toInt() }

    @Test fun `10 000 qator toliq keladi`() {
        val d = Doc((1..10_000).toList())
        val r = load(d)
        assertNull(r.error)
        assertEquals((1..10_000).toList(), ids(r))
        assertEquals(10, d.calls)
    }

    @Test fun `yuklash paytida tovar qoshilsa ham hammasi keladi`() {
        val d = Doc((1..2500).toList())
        d.onPage = { if (it.calls == 2) { it.ids = listOf(9001, 9002) + it.ids; it.updated = "v2" } }
        val r = load(d)
        assertNull(r.error)
        assertEquals(d.ids, ids(r))
        assertEquals("v2", r.updated)
    }

    @Test fun `tovar ochirilib boshqasi qoshilsa ham tushib qolmaydi`() {
        val d = Doc((1..2500).toList())
        // Soni o'sha-o'sha, lekin tartib siljidi
        d.onPage = { if (it.calls == 2) { it.ids = listOf(9001) + (1..2499); it.updated = "v2" } }
        val r = load(d)
        assertNull(r.error)
        assertEquals(listOf(9001) + (1..2499), ids(r))
    }

    @Test fun `toxtovsiz ozgarsa yarim royxat berilmaydi`() {
        val d = Doc((1..1500).toList())
        var yangi = 90_000
        d.onPage = { it.ids = listOf(yangi++) + it.ids; it.updated = "v${it.calls}" }
        val r = load(d)
        assertEquals("o'zgardi", r.error)
        assertEquals(0, r.rows.size)
    }

    @Test fun `qisqa uzilish yuklashni bekor qilmaydi`() {
        val d = Doc((1..1500).toList())
        var n = 0
        val r = InvRows.load({ o, l -> if (++n == 2) ApiResult.Error("uzildi", offline = true) else d.get(o, l) }, pause = {})
        assertNull(r.error)
        assertEquals(1500, r.rows.size)
    }
}
