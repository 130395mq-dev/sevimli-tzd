package uz.sevimli.tzd

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * SERVERNI ALMASHTIRISH: Jamlov serveri (MoySklad) <-> Sevimli ERP.
 *
 * NEGA KERAK. Do'kon MoySklad'dan o'z ERP'siga o'tadi. Terminallarni bittalab
 * qayta sozlash (yangi token, sklad tanlash) — o'nlab apparatda bir kunlik ish va
 * xato manbai. Shuning uchun terminal O'ZI ko'chadi:
 *
 *   1. ERP'da har terminal oldindan tayyorlab qo'yiladi — AYNI SHU token va sklad bilan.
 *   2. Terminal vaqti-vaqti bilan ERP'dan so'raydi: "men qaysi serverda ishlashim kerak?"
 *      (`/api/tzd/server`). ERP terminalni tanimasa (401) — hech narsa o'zgarmaydi.
 *   3. Javob hozirgi serverdan farq qilsa — terminal yuborilmagan hujjati va yarim
 *      qolgan qoralamasi YO'Qligini tekshiradi, yangi server shu tokenni qabul
 *      qilishiga ishonch hosil qiladi va shundan keyingina ko'chadi.
 *   4. Qaytish ham xuddi shunday: ERP'da terminal "Jamlov" deb belgilansa — qaytadi.
 *
 * XAVFSIZLIK. Server manzillari SHU YERDA qat'iy yozilgan. Serverdan faqat
 * "erp" yoki "jamlov" degan so'z olinadi, manzil EMAS — aks holda buzilgan yoki
 * soxta javob tokenni begona manzilga yuborishga majbur qila olardi.
 *
 * MA'LUMOT. Ikki serverda tovar, sklad va kontragent raqamlari BOSHQA. Shuning uchun
 * ko'chishda mahalliy katalog, kontragentlar va sinx belgilari tozalanadi va yangi
 * serverdan qayta yuklanadi. Yarim qolgan hujjatda eski serverning raqamlari turadi —
 * shu sababli qoralama bor paytda ko'chilmaydi.
 */
object ServerSwitch {

    const val JAMLOV = "jamlov"
    const val ERP = "erp"

    const val JAMLOV_URL = "https://web-production-e3caa.up.railway.app"
    const val ERP_URL = "https://erp-production-bc92.up.railway.app"

    /** Tekshiruvlar orasidagi eng kam vaqt. O'tish kuni terminal 2-3 daqiqada ko'chadi. */
    private const val CHECK_EVERY_MS = 2 * 60 * 1000L
    private const val TIMEOUT_MS = 7000

    @Volatile private var lastCheckAt = 0L
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    sealed class Outcome {
        /** O'zgarish yo'q (yoki tekshirib bo'lmadi — keyingi safar). */
        object None : Outcome()
        /** Ko'chish kerak, lekin yuborilmagan hujjat yoki qoralama bor. */
        data class Waiting(val target: String, val pending: Int, val drafts: Boolean) : Outcome()
        /** Ko'chdi. */
        data class Switched(val target: String, val storeName: String) : Outcome()
        /** Qo'lda almashtirishda xato (xabari bilan). */
        data class Failed(val message: String) : Outcome()
    }

    fun urlOf(server: String): String = if (server == ERP) ERP_URL else JAMLOV_URL

    /** Terminal hozir qaysi serverda. */
    fun current(ctx: Context): String = if (Config.baseUrl(ctx) == ERP_URL) ERP else JAMLOV

    fun label(server: String): String = if (server == ERP) "Sevimli ERP" else "Jamlov"

    /**
     * ERP'dan so'raydi va kerak bo'lsa ko'chadi. FON oqimida chaqiring.
     * Qayta kirishdan himoyalangan; tez-tez chaqirilsa — o'zini cheklaydi.
     */
    fun check(ctx: Context, force: Boolean = false): Outcome {
        val app = ctx.applicationContext
        if (Config.token(app).isBlank() || !Config.isConfigured(app)) return Outcome.None
        val now = System.currentTimeMillis()
        if (!force && now - lastCheckAt < CHECK_EVERY_MS) return Outcome.None
        if (!busy.compareAndSet(false, true)) return Outcome.None
        try {
            lastCheckAt = now
            val r = request(app, ERP_URL, "GET", "server", null) ?: return Outcome.None
            if (r.code != 200) return Outcome.None          // ERP bu terminalni tanimaydi — joyida qoladi
            val target = when (r.json.optString("server")) {
                ERP -> ERP
                JAMLOV -> JAMLOV
                else -> return Outcome.None
            }
            if (target == current(app)) {
                setManual(app, false)                       // ERP ham shu fikrda — qo'lda belgi kerak emas
                return Outcome.None
            }
            // Boshqaruvchi QO'LDA almashtirgan: ERP'dagi belgi to'g'rilanmaguncha
            // terminal o'z-o'zidan ortga qaytib ketmasin.
            if (isManual(app)) return Outcome.None
            return move(app, target, if (target == ERP) r.json else null)
        } catch (_: Throwable) {
            return Outcome.None
        } finally {
            busy.set(false)
        }
    }

    /**
     * QO'LDA almashtirish (Sozlamalar). Favqulodda yo'l: hozirgi server umuman
     * javob bermasa ham ishlaydi. Boshqaruvchi login-paroli KO'CHILADIGAN serverda
     * tekshiriladi — xodim o'zboshimchalik bilan almashtira olmaydi.
     */
    fun manual(ctx: Context, target: String, login: String, password: String): Outcome {
        val app = ctx.applicationContext
        if (target != ERP && target != JAMLOV) return Outcome.Failed("?")
        if (!busy.compareAndSet(false, true)) return Outcome.Failed(app.getString(R.string.server_busy))
        try {
            val body = JSONObject().put("login", login).put("password", password)
            val r = request(app, urlOf(target), "POST", "manager-login", body)
                ?: return Outcome.Failed(app.getString(R.string.server_no_answer))
            if (r.code != 200) {
                return Outcome.Failed(r.json.optString("error").ifBlank { "HTTP ${r.code}" })
            }
            val out = move(app, target, null, manual = true)
            if (out is Outcome.Switched) setManual(app, true)
            return out
        } catch (e: Throwable) {
            return Outcome.Failed(e.message ?: app.getString(R.string.unknown_error))
        } finally {
            busy.set(false)
        }
    }

    /** Ko'chish: tekshiruvlar, keyin bitta qadamda almashtirish. */
    private fun move(app: Context, target: String, known: JSONObject?, manual: Boolean = false): Outcome {
        // 1) Yuborilmagan hujjatlar HOZIRGI serverga ketishi kerak — avval urinib ko'ramiz.
        if (OfflineQueue.size(app) > 0) {
            try { OfflineQueue.flushBlocking(app) } catch (_: Throwable) {}
        }
        val pending = OfflineQueue.size(app)
        val drafts = DraftStore.any(app)
        if (pending > 0 || drafts) {
            val w = Outcome.Waiting(target, pending, drafts)
            return if (manual) Outcome.Failed(waitingText(app, w)) else w
        }

        // 2) Yangi server shu tokenni qabul qiladimi va terminalning skladi bormi.
        val info = known ?: run {
            val p = request(app, urlOf(target), "GET", "ping", null)
                ?: return failOrNone(manual, app.getString(R.string.server_no_answer))
            if (p.code != 200) {
                return failOrNone(manual, p.json.optString("error").ifBlank { "HTTP ${p.code}" })
            }
            p.json
        }
        val storeId = info.optInt("store_id", 0)
        val storeName = if (info.isNull("store_name")) "" else info.optString("store_name")
        if (storeId <= 0) {
            return failOrNone(manual, app.getString(R.string.server_no_store))
        }

        // 3) Almashtirish. Sinx ketayotgan bo'lsa tugashini kutamiz — u eski serverdan
        //    olgan tovarlarni yangi server katalogiga aralashtirib yubormasin.
        CatalogSync.waitIdle(20_000L)
        if (!Config.setBaseUrl(app, urlOf(target))) {
            return failOrNone(manual, app.getString(R.string.unknown_error))
        }
        Config.setStore(app, storeId, storeName)
        Config.setOrg(app, "", "")
        CatalogSync.reset(app)
        Notices.invalidate()
        // Katalog fonda qayta yuklanadi; ungacha skan serverdan o'qiydi (sekinroq, lekin ishlaydi).
        try { SyncEngine.runOnce(app) } catch (_: Throwable) {}
        return Outcome.Switched(target, storeName)
    }

    private fun sw(ctx: Context) = ctx.getSharedPreferences("sevimli_server", Context.MODE_PRIVATE)
    private fun isManual(ctx: Context) = sw(ctx).getBoolean("manual", false)
    private fun setManual(ctx: Context, v: Boolean) {
        if (isManual(ctx) != v) sw(ctx).edit().putBoolean("manual", v).apply()
    }

    private fun failOrNone(manual: Boolean, msg: String): Outcome =
        if (manual) Outcome.Failed(msg) else Outcome.None

    fun waitingText(ctx: Context, w: Outcome.Waiting): String {
        val parts = ArrayList<String>()
        if (w.pending > 0) parts.add(ctx.getString(R.string.server_wait_pending_fmt, w.pending))
        if (w.drafts) parts.add(ctx.getString(R.string.server_wait_drafts))
        return ctx.getString(R.string.server_wait_fmt, label(w.target), parts.joinToString(" "))
    }

    private class Resp(val code: Int, val json: JSONObject)

    /**
     * To'g'ridan-to'g'ri so'rov — `Api.request` orqali EMAS: u hozirgi serverga
     * bog'langan va 401 larni sanab terminalni "uzilgan" deb belgilaydi. Bu yerda esa
     * 401 oddiy javob ("ERP bu terminalni hali tanimaydi").
     * null — tarmoq xatosi.
     */
    private fun request(ctx: Context, base: String, method: String, path: String, body: JSONObject?): Resp? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$base/api/tzd/$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = false      // token boshqa manzilga yo'naltirilmasin
                setRequestProperty("X-Device-Token", Config.token(ctx))
                setRequestProperty("X-Device-Id", Config.deviceId(ctx))
                setRequestProperty("X-App-Version", BuildConfig.VERSION_NAME)
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
            Resp(code, try { JSONObject(text) } catch (_: Exception) { JSONObject() })
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
