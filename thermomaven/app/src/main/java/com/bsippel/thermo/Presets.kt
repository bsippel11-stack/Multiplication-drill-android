package com.bsippel.thermo

import android.content.SharedPreferences

/** A food: the internal temperature to take it off at, and how to set the oven for it (°F). */
data class Cook(val name: String, val probeF: Int, val ovenMode: Ge.Mode, val ovenF: Int, val note: String = "") {
    val recommended get() = Setup(probeF, probeF, ovenMode, ovenF)
}

/** Everything one tap of Start cooking sets: both probe targets and the oven. */
data class Setup(val probe1F: Int, val probe2F: Int, val ovenMode: Ge.Mode, val ovenF: Int) {
    fun encode() = "$probe1F,$probe2F,${ovenMode.name},$ovenF"

    companion object {
        fun decode(s: String?): Setup? = runCatching {
            val p = s!!.split(",")
            Setup(p[0].toInt(), p[1].toInt(), Ge.Mode.valueOf(p[2]), p[3].toInt())
        }.getOrNull()
    }
}

object Presets {
    val COOKS = listOf(
        Cook("Chicken thighs", 175, Ge.Mode.BAKE, 400, "Tender at 175–185°"),
        Cook("Chicken breast", 160, Ge.Mode.BAKE, 400, "Rises to 165° resting"),
        Cook("Whole chicken", 165, Ge.Mode.BAKE, 425, "Thickest part of the thigh"),
        Cook("Chicken wings", 175, Ge.Mode.AIR_FRY, 400),
        Cook("Turkey breast", 160, Ge.Mode.BAKE, 350),
        Cook("Salmon", 125, Ge.Mode.BAKE, 400, "Medium; 145° for well done"),
        Cook("White fish", 140, Ge.Mode.BAKE, 400),
        Cook("Steak – medium rare", 130, Ge.Mode.BAKE, 275, "Reverse sear: sear after"),
        Cook("Steak – medium", 140, Ge.Mode.BAKE, 275, "Reverse sear: sear after"),
        Cook("Burgers", 160, Ge.Mode.AIR_FRY, 375),
        Cook("Pork chops", 145, Ge.Mode.BAKE, 400),
        Cook("Pork tenderloin", 145, Ge.Mode.BAKE, 425),
        Cook("Pork shoulder (pulled)", 203, Ge.Mode.BAKE, 275, "Low and slow"),
        Cook("Brisket", 203, Ge.Mode.BAKE, 275, "Low and slow"),
        Cook("Ribs", 200, Ge.Mode.BAKE, 275),
        Cook("Lamb – medium rare", 135, Ge.Mode.BAKE, 375),
        Cook("Prime rib", 125, Ge.Mode.BAKE, 250, "Pull for medium rare"),
        Cook("Meatloaf", 160, Ge.Mode.BAKE, 350),
    )
}

/** Remembers the setup last started for each food. */
class LastUsed(private val prefs: SharedPreferences) {
    fun get(food: String): Setup? = Setup.decode(prefs.getString("setup.$food", null))

    fun set(food: String, setup: Setup) {
        prefs.edit().putString("setup.$food", setup.encode()).apply()
    }
}
