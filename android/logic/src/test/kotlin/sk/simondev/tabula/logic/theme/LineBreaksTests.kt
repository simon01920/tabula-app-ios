package sk.simondev.tabula.logic.theme

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals

class LineBreaksTests {
    @Test
    fun `the last two short words stay together`() {
        assertEquals("How do you want to\u00A0start?", keepingLastWords("How do you want to start?"))
        for (text in listOf("", "Maths", "Add Subject", "Change a lesson", "a b incomprehensibilities misunderstandings")) assertEquals(text, keepingLastWords(text))
    }
}
