package com.bsippel.thermo

import android.content.SharedPreferences

/** A quick pick: a food and the temperature it's usually cooked to, in °F. */
data class Preset(val name: String, val recommendedF: Int, val note: String = "", val mode: Ge.Mode? = null)

object Presets {
    /** Internal (probe) temperatures: when to take it off the heat. */
    val FOOD = listOf(
        Preset("Chicken thighs", 175, "Tender at 175–185°"),
        Preset("Chicken breast", 160, "Rises to 165° resting"),
        Preset("Whole chicken / turkey", 165, "Thickest part of the thigh"),
        Preset("Chicken wings", 175),
        Preset("Salmon", 125, "Medium; 145° for well done"),
        Preset("White fish", 140),
        Preset("Steak – medium rare", 130),
        Preset("Steak – medium", 140),
        Preset("Burgers", 160),
        Preset("Pork chops / tenderloin", 145),
        Preset("Pork shoulder (pulled)", 203),
        Preset("Brisket", 203),
        Preset("Ribs", 200),
        Preset("Lamb – medium rare", 135),
        Preset("Prime rib", 125, "Pull for medium rare"),
    )

    /** Oven settings. */
    val OVEN = listOf(
        Preset("Bake (general)", 350, mode = Ge.Mode.BAKE),
        Preset("Cookies", 350, mode = Ge.Mode.BAKE),
        Preset("Roast vegetables", 425, mode = Ge.Mode.BAKE),
        Preset("Roast chicken", 425, mode = Ge.Mode.BAKE),
        Preset("Chicken thighs", 400, mode = Ge.Mode.BAKE),
        Preset("Salmon", 400, mode = Ge.Mode.BAKE),
        Preset("Frozen pizza", 425, mode = Ge.Mode.BAKE),
        Preset("Low & slow roast", 275, mode = Ge.Mode.BAKE),
        Preset("Air fry (fries, wings)", 400, mode = Ge.Mode.AIR_FRY),
        Preset("Keep warm", 170, mode = Ge.Mode.WARM),
    )
}

/** Remembers the temperature last used for each quick pick, per place (probe or oven). */
class LastUsed(private val prefs: SharedPreferences) {
    private fun key(place: String, preset: String) = "last.$place.$preset"

    fun get(place: String, preset: String): Int? =
        prefs.getInt(key(place, preset), -1).takeIf { it > 0 }

    fun set(place: String, preset: String, tempF: Int) {
        prefs.edit().putInt(key(place, preset), tempF).apply()
    }
}
