package com.ember.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Every phone a batch has gone to or come from. Keyed by name: the public id rotates daily. */
object Friends {
    var all by mutableStateOf<List<Friend>>(emptyList())
        private set

    fun load(ctx: Context) {
        all = Roster.decode(prefs(ctx).getString("friends", "").orEmpty())
    }

    /** [tag] is the other side's endpoint name. */
    fun met(ctx: Context, tag: String) {
        load(ctx)
        save(ctx, Roster.add(all, tag))
    }

    fun forget(ctx: Context, name: String) {
        load(ctx)
        save(ctx, all.filterNot { it.name == name })
    }

    private fun save(ctx: Context, list: List<Friend>) {
        all = list
        prefs(ctx).edit().putString("friends", Roster.encode(list)).apply()
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("ember", Context.MODE_PRIVATE)
}
