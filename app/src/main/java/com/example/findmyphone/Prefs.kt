package com.example.findmyphone

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("find_my_phone_prefs", Context.MODE_PRIVATE)

    fun getKeyword(): String = sp.getString(KEY_KEYWORD, "") ?: ""

    fun setKeyword(value: String) {
        sp.edit().putString(KEY_KEYWORD, value).apply()
    }

    companion object {
        private const val KEY_KEYWORD = "keyword"
    }
}
