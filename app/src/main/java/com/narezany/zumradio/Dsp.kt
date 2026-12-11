package com.narezany.zumradio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Биквад-полосовой фильтр второго порядка.
 * Нужен, чтобы голос звучал "как из рации": узкая полоса, без низа и верха.
 */
internal class Bandpass(sampleRate: Int, centerHz: Double, q: Double) {

    private val b0: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double

    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    init {
        val w0 = 2.0 * PI * centerHz / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        b0 = alpha / a0
        b2 = -alpha / a0
        a1 = -2.0 * cos(w0) / a0
        a2 = (1.0 - alpha) / a0
    }

    fun process(x: Double): Double {
        val y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = x
        y2 = y1
        y1 = y
        return y
    }

    fun reset() {
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
    }
}

/** Генератор шума эфира: шипение и лёгкий треск. */
internal class Hiss(seed: Int) {

    private val rand = Random(seed)
    private var lowPass = 0.0

    fun next(amount: Float): Double {
        val white = rand.nextDouble() * 2.0 - 1.0
        lowPass += 0.18 * (white - lowPass)
        return lowPass * 1.6 * amount
    }
}
