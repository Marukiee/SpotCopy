package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun twoStaffsOneUnderTheOtherGoOn() {
        // The Middle's intro has two staffs one under the other: one staff of six strings that goes on, not twelve strings.
        val two = TabStaff.parse("e|--0--|\nB|--1--|\n\ne|--3--|\nB|--5--|")!!
        assertEquals(listOf("e", "B"), two.names)
        assertEquals(listOf("0", "1", "3", "5"), two.bars.flatMap { b -> b.notes.map { it.text } })
        val six = "E|---|\nB|---|\nG|-2-|\nD|---|\nA|---|\nE|---|\n   PM-|"
        val staff = TabStaff.parse(six + "\n" + six)!!
        assertEquals(listOf("E", "B", "G", "D", "A", "E"), staff.names)
        assertEquals(2, staff.bars.size)
        assertEquals(2, staff.marks.size)
        // The second PM lies under the second staff.
        assertTrue(staff.marks[1].from >= staff.bars[0].columns)
    }

    @Test fun notTab() {
        assertNull(TabStaff.parse("Strum softly, then louder"))
    }
}
