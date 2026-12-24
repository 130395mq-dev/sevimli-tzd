package uz.sevimli.tzd

import org.json.JSONArray
import org.json.JSONObject

/**
 * Sanoq hujjati qatorlarini serverdan TO'LIQ yuklash (sahifalab).
 *
 * NEGA ALOHIDA. Yuklash paytida hujjat o'zgarishi mumkin: menejer kompyuterda
 * "Saqlash" bosadi yoki "Дополнить из остатков" bilan tovar qo'shadi. Unda
 * sahifalar siljiydi — bir tovar ikki marta kelib, boshqasi umuman kelmay
 * qolardi va xodim buni BILMASDI. Endi yig'ilgan ro'yxat server aytgan son
 * bilan solishtiriladi, mos kelmasa boshidan yuklanadi.
 */
object InvRows {
    /** Bitta sahifadagi qatorlar. */
    const val PAGE = 1000
    /** Bitta sahifani necha marta qayta so'rash. */
    private const val PAGE_TRIES = 3
    /** Ro'yxat yuklash paytida o'zgarib qolsa — necha marta boshidan. */
    private const val FULL_TRIES = 3

    /** @param error null — hammasi to'liq keldi; aks holda xato matni. */
    class Result(val rows: List<JSONObject>, val total: Int, val updated: String,
                 val error: String?)

    /**
     * @param get       (offset, limit) -> server javobi
     * @param progress  (kelgani, jami)
     * @param changed   ro'yxat to'liq yig'ilmaganda ko'rsatiladigan matn
     * @param pause     qayta urinishdan oldingi kutish (testda — bo'sh)
     */
    fun load(
        get: (offset: Int, limit: Int) -> ApiResult,
        progress: (loaded: Int, total: Int) -> Unit = { _, _ -> },
        changed: String = "",
        pause: (ms: Long) -> Unit = { Thread.sleep(it) },
    ): Result {
        repeat(FULL_TRIES) { urinish ->
            val rows = ArrayList<JSONObject>()
            var total = 0
            var first = ""
            var last = ""
            var offset = 0
            while (true) {
                var r = get(offset, PAGE)
                var attempt = 1
                while (r !is ApiResult.Success && attempt < PAGE_TRIES) {
                    pause(1200L * attempt)
                    r = get(offset, PAGE)
                    attempt++
                }
                if (r !is ApiResult.Success) {
                    return Result(emptyList(), 0, "", (r as ApiResult.Error).message)
                }
                val arr = r.json.optJSONArray("positions") ?: JSONArray()
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { rows.add(it) }
                total = r.json.optInt("total", rows.size)
                last = r.json.optString("updated", "")
                if (offset == 0) first = last
                progress(rows.size, total)
                val next = r.json.optInt("next_offset", 0)
                if (next <= offset) break
                offset = next
            }
            if (rows.size == total && first == last) return Result(rows, total, last, null)
            // Yuklash paytida hujjat o'zgardi — boshidan. Boshqa terminallar
            // to'xtovsiz saqlab turgan bo'lsa ham xodim kutib qolmasin: oxirgi
            // urinishda soni to'g'ri va takrorsiz ro'yxat qabul qilinadi.
            val takrorsiz = rows.distinctBy { it.optString("product_moysklad_id") }.size == rows.size
            if (urinish == FULL_TRIES - 1 && rows.size == total && takrorsiz)
                return Result(rows, total, last, null)
        }
        return Result(emptyList(), 0, "", changed)
    }
}
