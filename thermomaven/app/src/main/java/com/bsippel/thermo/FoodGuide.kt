package com.bsippel.thermo

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * A built-in guide for looking up a food's temperatures when adding one: the internal
 * temperature to take it off at (°F) and a usual oven setting. Works offline.
 * Pull temperatures: meat keeps rising a few degrees while it rests.
 */
object FoodGuide {
    private data class Entry(val cook: Cook, val keywords: String)

    private fun e(name: String, probeF: Int, mode: Ge.Mode, ovenF: Int, note: String = "", keywords: String = "") =
        Entry(Cook(name, probeF, mode, ovenF, note), "$name $keywords".lowercase())

    private val B = Ge.Mode.BAKE
    private val A = Ge.Mode.AIR_FRY

    private val ENTRIES = listOf(
        // Poultry (USDA safe: 165°)
        e("Chicken thighs", 175, B, 400, "Tender at 175–185°", "thigh bone-in boneless"),
        e("Chicken drumsticks", 175, B, 400, "Tender at 175–185°", "drumstick legs leg"),
        e("Chicken breast", 160, B, 400, "Rises to 165° resting", "breasts boneless"),
        e("Bone-in chicken breast", 160, B, 400, "Rises to 165° resting", "split breast"),
        e("Whole chicken", 165, B, 425, "Thickest part of the thigh", "roast roasted bird"),
        e("Spatchcock chicken", 165, B, 425, "Thickest part of the thigh", "butterflied"),
        e("Chicken wings", 175, A, 400, "Crispier at 175–190°", "wing"),
        e("Chicken tenders", 165, A, 400, "", "tenderloins strips nuggets"),
        e("Cornish hen", 165, B, 400, "", "game hen"),
        e("Whole turkey", 165, B, 325, "Thickest part of the thigh", "thanksgiving bird roast"),
        e("Turkey breast", 160, B, 350, "Rises to 165° resting", ""),
        e("Turkey legs", 175, B, 350, "", "leg drumstick"),
        e("Duck breast", 135, B, 400, "Medium rare; USDA says 165°", "magret"),
        e("Whole duck", 165, B, 350, "", "roast"),
        e("Ground chicken or turkey", 165, B, 375, "", "minced patties burger burgers meatballs"),
        e("Poultry (any)", 165, B, 375, "USDA safe minimum", "chicken turkey duck goose bird"),
        // Beef
        e("Steak – rare", 120, B, 275, "Reverse sear: sear after", "ribeye strip sirloin filet beef"),
        e("Steak – medium rare", 130, B, 275, "Reverse sear: sear after", "ribeye strip sirloin filet mignon beef"),
        e("Steak – medium", 140, B, 275, "Reverse sear: sear after", "ribeye strip sirloin filet beef"),
        e("Steak – medium well", 150, B, 275, "Reverse sear: sear after", "beef"),
        e("Steak – well done", 160, B, 275, "", "beef"),
        e("Prime rib", 125, B, 250, "Pull for medium rare", "standing rib roast beef"),
        e("Beef tenderloin roast", 130, B, 425, "Medium rare", "chateaubriand filet whole"),
        e("Roast beef", 130, B, 325, "Medium rare", "top round sirloin eye of round roast"),
        e("Tri-tip", 130, B, 275, "Medium rare; sear after", "beef"),
        e("Brisket", 203, B, 275, "Probe-tender; low and slow", "beef point flat"),
        e("Pot roast", 205, B, 300, "Fall-apart tender", "chuck roast beef braise"),
        e("Short ribs", 205, B, 300, "Fall-apart tender", "beef braised"),
        e("Burgers", 160, A, 375, "", "hamburger patties ground beef"),
        e("Meatloaf", 160, B, 350, "", "ground beef"),
        e("Meatballs", 160, B, 400, "", "ground beef pork"),
        e("Beef (any)", 135, B, 350, "Medium rare; ground beef 160°", "beef"),
        // Pork
        e("Pork chops", 145, B, 400, "", "chop bone-in boneless"),
        e("Pork tenderloin", 145, B, 425, "", "tenderloin"),
        e("Pork loin roast", 145, B, 350, "", "roast loin"),
        e("Pork shoulder (pulled)", 203, B, 275, "Low and slow", "pulled pork butt boston"),
        e("Pork belly", 195, B, 300, "", "belly"),
        e("Baby back ribs", 200, B, 275, "Bend test: they crack", "ribs pork"),
        e("Spare ribs", 200, B, 275, "Bend test: they crack", "ribs pork st louis"),
        e("Ham (fully cooked)", 140, B, 325, "Reheating", "spiral glazed easter christmas"),
        e("Fresh ham", 145, B, 325, "", "raw uncured"),
        e("Sausages", 160, B, 375, "", "sausage brats bratwurst italian"),
        e("Pork (any)", 145, B, 375, "Ground pork 160°", "pork"),
        // Lamb, veal, game
        e("Lamb chops", 135, B, 400, "Medium rare", "lamb chop"),
        e("Leg of lamb", 135, B, 350, "Medium rare", "lamb roast"),
        e("Rack of lamb", 130, B, 425, "Medium rare", "lamb"),
        e("Lamb shoulder (pulled)", 200, B, 300, "Fall-apart tender", "lamb"),
        e("Veal chops", 140, B, 400, "", "veal"),
        e("Venison steak", 130, B, 275, "Medium rare", "deer elk game"),
        e("Venison roast", 130, B, 325, "Medium rare", "deer elk game"),
        e("Bison burgers", 160, B, 375, "", "buffalo ground"),
        // Fish and seafood (FDA safe: 145°)
        e("Salmon", 125, B, 400, "Medium; 145° for well done", "fish fillet"),
        e("Tuna steak", 115, B, 450, "Rare; sear it", "ahi fish"),
        e("White fish", 140, B, 400, "", "cod halibut haddock tilapia sea bass snapper pollock fish"),
        e("Trout", 145, B, 400, "", "fish"),
        e("Swordfish", 135, B, 400, "", "fish"),
        e("Shrimp", 120, B, 400, "", "prawns"),
        e("Lobster tail", 140, B, 425, "", "lobster"),
        e("Scallops", 125, B, 425, "", "scallop"),
        e("Fish (any)", 145, B, 400, "FDA safe minimum", "fish seafood"),
        // Everything else
        e("Casserole", 165, B, 375, "", "lasagna baked ziti bake"),
        e("Stuffing", 165, B, 350, "", "dressing"),
        e("Leftovers (reheat)", 165, B, 350, "", "reheat reheating"),
        e("Quiche", 160, B, 350, "", "egg frittata strata"),
        e("Bread", 200, B, 375, "190–210° depending on loaf", "loaf sourdough"),
        e("Banana bread", 200, B, 350, "", "quick bread zucchini"),
        e("Cheesecake", 150, B, 325, "Center still wobbles", "cheese cake"),
    )

    /** The best matches for what's typed, best first. */
    fun search(query: String, limit: Int = 6): List<Cook> {
        val words = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptyList()
        val q = query.trim().lowercase()
        return ENTRIES.map { entry ->
            val tokens = entry.keywords.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            var score = 0
            for (w in words) {
                score += when {
                    tokens.any { it == w || it == w.removeSuffix("s") || it.removeSuffix("s") == w } -> 3
                    tokens.any { it.startsWith(w) } -> 2
                    else -> 0
                }
            }
            if (entry.cook.name.lowercase().startsWith(q)) score += 3
            // A general "(any)" entry only when nothing more specific matches as well.
            if (entry.cook.name.endsWith("(any)")) score -= 1
            entry to score
        }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Entry, Int>> { it.second }.thenBy { it.first.cook.name.length })
            .take(limit)
            .map { it.first.cook }
    }
}

/** Foods you've added. Saved on the phone. */
class MyFoods(private val prefs: SharedPreferences) {
    fun all(): List<Cook> = runCatching {
        val a = JSONArray(prefs.getString("myfoods", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Cook(o.getString("name"), o.getInt("probeF"), Ge.Mode.valueOf(o.getString("mode")), o.getInt("ovenF"), o.optString("note"))
        }
    }.getOrDefault(emptyList())

    fun add(cook: Cook) = save(all().filterNot { it.name.equals(cook.name, ignoreCase = true) } + cook)

    fun remove(name: String) = save(all().filterNot { it.name == name })

    private fun save(list: List<Cook>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("name", it.name).put("probeF", it.probeF).put("mode", it.ovenMode.name).put("ovenF", it.ovenF).put("note", it.note))
        }
        prefs.edit().putString("myfoods", a.toString()).apply()
    }
}
