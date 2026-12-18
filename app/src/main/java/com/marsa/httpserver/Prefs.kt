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

    val token: String
        get() {
            val saved = sp.getString("token", null)
            if (saved != null) return saved
            val chars = "abcdefghjkmnpqrstuvwxyz23456789"
            val rnd = SecureRandom()
            val t = (1..8).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
            sp.edit().putString("token", t).apply()
            return t
        }
}
