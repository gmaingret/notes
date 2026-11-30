package com.gmaingret.notes.widget

import com.gmaingret.notes.widget.add.filterSuggestions
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetShoppingTest {

    private fun b(id: String, done: Boolean) = WidgetBullet(id, id, done)

    @Test
    fun `ticked items sink to the bottom, each group keeps its order`() {
        val sorted = sortDoneLast(listOf(b("a", true), b("b", false), b("c", true), b("d", false)))
        assertEquals(listOf("b", "d", "a", "c"), sorted.map { it.id })
    }

    @Test
    fun `suggestions - empty text shows the most frequent`() {
        val all = listOf("bread", "eggs", "tuna", "mais")
        assertEquals(listOf("bread", "eggs"), filterSuggestions(all, "", max = 2))
    }

    @Test
    fun `suggestions - accent and case insensitive, word-start matches first`() {
        val all = listOf("pain de mie", "crème fraîche", "épinards", "chocolat", "Crêpes")
        assertEquals(listOf("crème fraîche", "Crêpes"), filterSuggestions(all, "CRE"))
        assertEquals(listOf("épinards"), filterSuggestions(all, "epi"))
        // word start ("mie") before substring inside a word ("chocolat" has no "mi")
        assertEquals(listOf("pain de mie"), filterSuggestions(all, "mi"))
    }

    @Test
    fun `suggestions - an exact match of the typed text is not repeated`() {
        assertEquals(emptyList<String>(), filterSuggestions(listOf("eggs"), "Eggs"))
    }
}
