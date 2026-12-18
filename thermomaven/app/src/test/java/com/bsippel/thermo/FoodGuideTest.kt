package com.bsippel.thermo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodGuideTest {
    private fun first(q: String) = FoodGuide.search(q).first().name

    @Test fun findsFoodsByNameAndOtherWords() {
        assertEquals("Duck breast", first("duck breast"))
        assertEquals("Steak – medium rare", first("ribeye medium rare"))
        assertEquals("Casserole", first("lasagna"))
        assertEquals("White fish", first("halibut"))
        assertEquals("Pork shoulder (pulled)", first("pulled pork"))
        assertEquals("Chicken wings", first("wings"))
    }

    @Test fun generalTypeComesAfterSpecificOnes() {
        val r = FoodGuide.search("chicken").map { it.name }
        assertTrue(r.isNotEmpty())
        assertTrue(r.first() != "Poultry (any)")
        assertEquals("Poultry (any)", first("goose"))
    }

    @Test fun nothingForGibberishOrEmpty() {
        assertTrue(FoodGuide.search("xqzv").isEmpty())
        assertTrue(FoodGuide.search(" ").isEmpty())
    }

    @Test fun duckBreastTemperatures() {
        val d = FoodGuide.search("duck breast").first()
        assertEquals(135, d.probeF)
        assertEquals(Ge.Mode.BAKE, d.ovenMode)
        assertEquals(400, d.ovenF)
    }
}
