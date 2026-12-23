package com.ember.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One batch going to several phones: who is in line, who is being served, who is still owed it.
 * Phones are matched by public id, never by name: two "Pixel 7"s are two phones.
 */
class FanQueue {
    private val _queue = MutableStateFlow<List<TapViewModel.Target>>(emptyList())
    val queue: StateFlow<List<TapViewModel.Target>> = _queue.asStateFlow()

    /** Which of [queue] is being served right now. */
    private val _at = MutableStateFlow(0)
    val at: StateFlow<Int> = _at.asStateFlow()

    /** Names still owed, from a queue that stalled or outlived the app. */
    private val _owed = MutableStateFlow<List<String>>(emptyList())
    val owed: StateFlow<List<String>> = _owed.asStateFlow()

    private var owing = emptyList<Tray.Item>()
    private var served = emptyList<Tray.Item>()
    private val skipped = mutableSetOf<String>()

    val current get() = _queue.value.getOrNull(_at.value)
    val next get() = _queue.value.getOrNull(_at.value + 1)
    val names get() = _queue.value.map { it.name }

    /** True if this phone already has the batch. */
    fun has(id: String) = served.any { it.id == id }

    fun start(targets: List<TapViewModel.Target>) {
        _queue.value = targets
        _at.value = 0
    }

    fun advance() { _at.value += 1 }

    fun skip() { current?.let { skipped += it.id } }

    /** The line is finished. Returns the names that were skipped, empty if everyone has it. */
    fun finish(): List<String> {
        val left = _queue.value.filter { it.id in skipped }
        if (left.isEmpty()) clear()
        else {
            owing = left.map { Tray.Item(it.name, it.colour, false, it.id) }
            _owed.value = left.map { it.name }
            _queue.value = emptyList()
            _at.value = 0
        }
        return left.map { it.name }
    }

    /** What to write to disk. */
    fun items(): List<Tray.Item> {
        val live = _queue.value
        return if (live.isEmpty()) owing + served
        else live.mapIndexed { i, t -> Tray.Item(t.name, t.colour, i < _at.value && t.id !in skipped, t.id) }
    }

    fun restore(items: List<Tray.Item>) {
        served = items.filter { it.done }
        owing = items.filter { !it.done }
        _owed.value = owing.map { it.name }
    }

    fun clear() {
        _queue.value = emptyList()
        _at.value = 0
        _owed.value = emptyList()
        owing = emptyList()
        served = emptyList()
        skipped.clear()
    }
}
