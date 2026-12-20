package com.ember.app

import android.content.Context
import java.util.Random

/**
 * The colour this phone shows up as in another phone's ring. One is picked the first time Ember runs and kept,
 * so a phone is recognisably itself on the next transfer too.
 *
 * It travels in the advertising name ([Tag]), which is the only thing another phone can see before connecting.
 */
object Colour {
    private const val PREFS = "ember"
    private const val KEY = "colour"

    /** A small, chosen palette rather than a random hue: every one of these reads against black paper. */
    private val palette = intArrayOf(
        0xFF8E9CFF.toInt(),   // periwinkle, the app's own accent
        0xFFFF8A4C.toInt(),   // ember
        0xFF63D9B6.toInt(),   // sea glass
        0xFFE36AA8.toInt(),   // rose
        0xFFFFD166.toInt(),   // gold
        0xFF9B7BFF.toInt(),   // iris
        0xFF4FC3F7.toInt(),   // sky
        0xFFB6E36A.toInt(),   // moss
    )

    fun of(ctx: Context): Int {
        val prefs = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY, 0)
        if (saved != 0) return saved
        val fresh = palette[Random().nextInt(palette.size)]
        prefs.edit().putInt(KEY, fresh).apply()
        return fresh
    }
}
