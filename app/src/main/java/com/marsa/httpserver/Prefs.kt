package com.marsa.httpserver

import android.content.Context
import java.security.SecureRandom

class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("marsa", Context.MODE_PRIVATE)

    var treeUri: String?
        get() = sp.getString("tree", null)
        set(v) {
            sp.edit().putString("tree", v).apply()
        }

    val port: Int get() = 8080

    var pin: String
    get() {
        val saved = sp.getString("pin", null)
        if (saved != null && saved.length == 5) return saved
        val p = "%05d".format(SecureRandom().nextInt(100000))
        sp.edit().putString("pin", p).apply()
        return p
    }
    set(v) {
        sp.edit().putString("pin", v).apply()
    }
    var ytKey: String
    get() = sp.getString("ytkey", "") ?: ""
    set(v) {
        sp.edit().putString("ytkey", v.trim()).apply()
    }
}
