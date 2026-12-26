package com.ember.app

import android.content.Context
import android.graphics.Color
import java.util.Random

/**
 * The colour of this phone's orb, on its own screen and in another phone's ring. Rolled once per install.
 *
 * It travels in the advertising name ([Tag]), which is the only thing another phone can see before connecting.
 */
object Colour {
    fun of(ctx: Context): Int {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("ember", Context.MODE_PRIVATE)
        val saved = prefs.getInt("colour", 0)
        if (saved != 0) return saved
        // Any hue, fixed saturation and value, so every roll is equally bright.
        val fresh = Color.HSVToColor(floatArrayOf(Random().nextFloat() * 360f, .60f, .96f))
        prefs.edit().putInt("colour", fresh).apply()
        return fresh
    }
}
