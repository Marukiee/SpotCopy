package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Tab read into a staff: strings, bars, notes and remarks. Made up. */
class TabStaffTest {
    @Test fun stringsBarsNotesAndPalmMuting() {
        val tab = "e|-------|-------|\nB|-------|-------|\nA|-3-5-12|-0-x-h-|\n   PM------------|"
        val staff = TabStaff.parse(tab)!!
        assertEquals(listOf("e", "B", "A"), staff.names)
        assertEquals(2, staff.bars.size)
        assertEquals(listOf("3", "5", "12"), staff.bars[0].notes.map { it.text })
        assertEquals(2, staff.bars[0].notes.last().span)
        assertEquals(listOf("0", "×", "h"), staff.bars[1].notes.map { it.text })
        assertEquals(listOf(2, 2), staff.bars.map { it.notes.first().string })
        assertEquals("PM", staff.marks.single().label)
    }

    @Test fun notTab() {
        assertNull(TabStaff.parse("Strum softly, then louder"))
    }
}
