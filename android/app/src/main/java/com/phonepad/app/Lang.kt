package com.phonepad.app

import android.app.Activity
import android.app.AlertDialog
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import java.util.Locale

/**
 * Ngôn ngữ của app: theo điện thoại, hoặc do người dùng chọn (nút 🌐). Chữ nằm ở res/values-xx, sinh ra từ
 * lang/<mã>.json (tools/gen_lang.py). Android 13+ tự nhớ lựa chọn của từng app; cũ hơn thì app tự nhớ.
 */
object Lang {
    /** Mã ngôn ngữ đang hiện ("vi", "en"...): gửi kèm mọi yêu cầu để máy tính trả lời đúng thứ tiếng. */
    @Volatile var tag = "en"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pp", Context.MODE_PRIVATE)

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val code = prefs(base).getString("lang", "").orEmpty()
        if (code.isEmpty()) return base
        return base.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(code)) })
    }

    private fun chosen(a: Activity): String =
        if (Build.VERSION.SDK_INT >= 33) a.getSystemService(LocaleManager::class.java).applicationLocales
            .let { if (it.isEmpty) "" else it[0].language.let { l -> if (l == "in") "id" else l } }
        else prefs(a).getString("lang", "").orEmpty()

    fun choose(a: Activity) {
        val items = a.resources.getStringArray(R.array.langs).map { it.substringBefore('|') to it.substringAfter('|') }
            .sortedBy { it.second.lowercase(Locale.ROOT) }
        val codes = listOf("") + items.map { it.first }
        val names = listOf(a.getString(R.string.system_lang)) + items.map { it.second }
        AlertDialog.Builder(a).setTitle(R.string.language)
            .setSingleChoiceItems(names.toTypedArray(), codes.indexOf(chosen(a)).coerceAtLeast(0)) { d, i ->
                d.dismiss()
                if (Build.VERSION.SDK_INT >= 33) {
                    a.getSystemService(LocaleManager::class.java).applicationLocales =
                        if (codes[i].isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(codes[i])
                } else {
                    prefs(a).edit().putString("lang", codes[i]).apply()
                    a.recreate()
                }
            }.setNegativeButton(R.string.close, null).show()
    }
}

/** Mọi màn hình của app kế thừa lớp này để hiện đúng ngôn ngữ đã chọn. */
open class BaseActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(Lang.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.tag = getString(R.string.lang_code)
    }
}
