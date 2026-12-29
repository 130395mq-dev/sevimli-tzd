package uz.sevimli.tzd

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import uz.sevimli.tzd.databinding.ActivityProductSearchBinding
import java.text.NumberFormat
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Shtrix kodi bo'lmagan (yoki topilmagan) mahsulotlarni nomi/kodi bo'yicha
 * qidirib, ro'yxatdan qo'lda tanlash uchun ekran.
 */
class ProductSearchActivity : AppCompatActivity() {

    private lateinit var b: ActivityProductSearchBinding
    private val handler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private val fmt = NumberFormat.getInstance(Locale("uz"))

    /**
     * Приёмка / Возврат поставщику ekranlaridan chaqirilganda ro'yxatda
     * SOTUV emas, KIRIM narxi ko'rsatiladi. Bu ekran hamma hujjat turiga
     * umumiy, shuning uchun chaqiruvchi qaysi narx kerakligini aytadi.
     */
    private val buyMode: Boolean by lazy {
        intent.getStringExtra("price_mode") == "buy"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityProductSearchBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.btnBack.setOnClickListener { finish() }
        b.btnClear.setOnClickListener { b.search.setText("") }
        b.search.requestFocus()

        b.search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim() ?: ""
                b.btnClear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                searchRunnable?.let { handler.removeCallbacks(it) }
                searchRunnable = Runnable { load(q) }
                handler.postDelayed(searchRunnable!!, 350)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun load(q: String) {
        b.list.removeAllViews()
        if (q.length < 2) {
            showHint(getString(R.string.search_hint_2), getString(R.string.min_2_chars))
            b.loading.visibility = View.GONE
            return
        }
        b.hint.visibility = View.GONE
        b.loading.visibility = View.VISIBLE
        thread {
            // 1) TEZLIK: avval mahalliy bazadan — natija bir zumda chiqadi.
            //    Ilgari har harfda serverni kutardik (0.4–1 soniya) va qidiruv
            //    "kechikayapti" degan shikoyatlar shundan edi.
            val local = try { LocalDb.get(this).searchProductsResult(q) } catch (e: Exception) { null }
            val localCount = local?.optJSONArray("products")?.length() ?: 0
            val localHas = localCount > 0
            if (localHas) runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (currentQuery() == q) {
                    b.loading.visibility = View.GONE
                    render(local!!)
                }
            }

            // 2) Serverga FAQAT mahalliy bazada hech narsa topilmaganda boramiz.
            //
            //    ILGARI: mahalliy natija chiqqan bo'lsa ham server so'rovi
            //    baribir ketardi va javob kelganda ro'yxat qayta chizilardi.
            //    Foydalanuvchi ro'yxat ko'rinib, so'ng bir soniyadan keyin
            //    sakrab o'zgarganini ko'rardi — va har harf uchun yana bitta
            //    tarmoq so'rovi ketardi.
            // Mahalliy bazada YETARLI natija bo'lsa — serverga bormaymiz.
            // Kam natija bo'lsa (yoki umuman yo'q bo'lsa) serverdan so'raymiz:
            // MoySklad'ga hozirgina kiritilgan tovar shu yo'l bilan topiladi.
            if (localCount >= 3) return@thread
            val result = Api.get(this, "product-search", mapOf("q" to q))
            val json: org.json.JSONObject? = when (result) {
                is ApiResult.Success -> result.json
                is ApiResult.Error -> if (result.offline) local else null
            }
            val serverErr = (result as? ApiResult.Error)?.takeIf { !it.offline }?.message
            val srvCount = json?.optJSONArray("products")?.length() ?: 0
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (currentQuery() != q) return@runOnUiThread   // odam boshqa narsa yozdi
                b.loading.visibility = View.GONE
                if (json != null && (srvCount > 0 || !localHas)) {
                    render(json)
                } else if (!localHas) {
                    render(org.json.JSONObject().put("products", org.json.JSONArray()))
                }
                // Mahalliy natija ko'rinib turibdi — server xatosi bilan uni yo'qotmaymiz
                if (serverErr != null && !localHas) {
                    Toast.makeText(this, serverErr, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** Ayni damda qidiruv maydonida turgan matn (eskirgan javobni tashlash uchun). */
    private fun currentQuery(): String = b.search.text?.toString()?.trim() ?: ""

    private fun showHint(title: String, sub: String) {
        b.hintTitle.text = title
        b.hintSub.text = sub
        b.hint.visibility = View.VISIBLE
    }

    private fun render(json: JSONObject) {
        b.list.removeAllViews()
        val arr = json.optJSONArray("products") ?: return
        if (arr.length() == 0) {
            showHint(getString(R.string.nothing_found), getString(R.string.try_other_name))
            return
        }
        b.hint.visibility = View.GONE
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            b.list.addView(buildRow(p))
        }
    }

    private fun buildRow(p: JSONObject): View {
        val name = p.optString("name")
        val salePrice = p.optLong("price", 0)
        val buyPrice = p.optLong("buy_price", 0)
        // FAQAT ko'rsatish uchun. Keyingi ekranga IKKALASI ham uzatiladi.
        val price = if (buyMode) buyPrice else salePrice
        val qty = p.optDouble("store_qty", 0.0)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.bg_card_item)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(10f)
            layoutParams = lp
        }

        val avatar = FrameLayout(this).apply {
            background = getDrawable(R.drawable.bg_avatar)
            layoutParams = LinearLayout.LayoutParams(dp(44f), dp(44f))
        }
        val initial = TextView(this).apply {
            text = name.trim().take(1).uppercase().ifBlank { "?" }
            textSize = 18f
            setTextColor(getColor(R.color.brand))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        avatar.addView(initial)
        row.addView(avatar)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12f)
                marginEnd = dp(6f)
            }
        }
        val nameTv = TextView(this).apply {
            text = name
            textSize = 15f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(getColor(R.color.text_dark))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        col.addView(nameTv)

        // Kod / Artikul — MoySklad kodi bo'yicha qidirish va tanib olish uchun
        val code = p.optString("code")
        val article = p.optString("article")
        val meta = listOfNotNull(
            code.takeIf { it.isNotBlank() }?.let { "Kod: $it" },
            article.takeIf { it.isNotBlank() }?.let { "Art: $it" }
        ).joinToString("   \u00B7   ")
        if (meta.isNotEmpty()) {
            val codeTv = TextView(this).apply {
                text = meta
                textSize = 12f
                setTextColor(getColor(R.color.text_gray))
                setPadding(0, dp(2f), 0, 0)
            }
            col.addView(codeTv)
        }

        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7f) }
        }
        chips.addView(
            if (buyMode && price <= 0)
                pill(getString(R.string.buy_price_missing), R.color.warning_tint, R.color.warning)
            else
                pill(getString(R.string.sum_fmt, fmt.format(price)),
                     R.color.brand_tint, R.color.brand_dark))
        val inStock = qty > 0
        chips.addView(pill(
            getString(R.string.stock_pill_fmt, trimNum(qty)),
            if (inStock) R.color.green_tint else R.color.pill_gray,
            if (inStock) R.color.green_ok else R.color.text_gray
        ).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6f) })
        // Upakovka (blok) shtrixi bo'yicha topilgan bo'lsa — belgisini ko'rsatamiz
        val packQty = p.optDouble("pack_qty", 0.0)
        if (packQty > 0) {
            chips.addView(pill(
                "📦 1 × ${trimNum(packQty)}",
                R.color.brand_tint, R.color.brand_dark
            ).apply { (layoutParams as LinearLayout.LayoutParams).marginStart = dp(6f) })
        }
        col.addView(chips)
        row.addView(col)

        val chevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(getColor(R.color.text_gray))
            layoutParams = LinearLayout.LayoutParams(dp(22f), dp(22f))
        }
        row.addView(chevron)

        row.setOnClickListener {
            val data = Intent().apply {
                putExtra("p_moysklad_id", p.optString("moysklad_id"))
                putExtra("p_name", name)
                putExtra("p_price", salePrice)
                // KIRIM narxi - Приёмка va Возврат поставщику uchun.
                putExtra("p_buy_price", buyPrice)
                // ULGURJI (optom) narx - optom filialdagi Отгрузка uchun.
                putExtra("p_wholesale_price", p.optLong("wholesale_price", 0))
                putExtra("p_uom", p.optString("uom"))
                putExtra("p_article", p.optString("article"))
                putExtra("p_code", p.optString("code"))
                putExtra("p_barcode", p.optString("barcode"))
                putExtra("p_store_qty", qty)
                // Upakovka (blok) shtrixi bo'yicha topilgan bo'lsa — miqdorni
                // hisoblash uchun upakovka ichidagi sonni ham uzatamiz.
                putExtra("p_pack_qty", p.optDouble("pack_qty", 0.0))
            }
            setResult(RESULT_OK, data)
            finish()
        }
        return row
    }

    private fun pill(text: String, bgColor: Int, textColor: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(getColor(textColor))
            background = getDrawable(R.drawable.bg_pill)
            backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(bgColor))
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        }

    private fun trimNum(d: Double): String {
        // Yaxlitlash: `Double` da qo'shish ikkilik kasr xatosini to'playdi
        // (63.789 -> 63.788999999999994). Boshqa ekranlarda bor edi,
        // shu uchtasida tushib qolgan.
        val r = Math.round(d * 1000.0) / 1000.0
        return if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString()
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
