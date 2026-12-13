package com.familyhub.app

import com.familyhub.app.util.ContactsHelper
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ContactsHelperTest {

    private val referenceDate = LocalDate.of(2026, 8, 1)

    @Test
    fun `parseBirthday with standard ISO format yyyy-MM-dd upcoming this year`() {
        val result = ContactsHelper.parseBirthday("1995-08-15", "Alice", referenceDate)
        assertNotNull(result)
        assertEquals("Aug 15", result?.birthdayDate)
        assertEquals(14, result?.daysRemaining)
        assertEquals(31, result?.nextAge)
        assertFalse(result?.isToday ?: true)
        assertEquals("Alice", result?.contactName)
    }

    @Test
    fun `parseBirthday on exact same day isToday is true and daysRemaining is 0`() {
        val result = ContactsHelper.parseBirthday("2000-08-01", "Bob", referenceDate)
        assertNotNull(result)
        assertEquals("Aug 1", result?.birthdayDate)
        assertEquals(0, result?.daysRemaining)
        assertTrue(result?.isToday ?: false)
        assertEquals(26, result?.nextAge)
    }

    @Test
    fun `parseBirthday after birthday has passed rolls over to next year`() {
        val result = ContactsHelper.parseBirthday("1990-05-10", "Charlie", referenceDate)
        assertNotNull(result)
        assertEquals("May 10", result?.birthdayDate)
        // 2026-08-01 to 2027-05-10
        assertTrue((result?.daysRemaining ?: 0) > 200)
        assertEquals(37, result?.nextAge)
    }

    @Test
    fun `parseBirthday with vCard format without year --MM-dd`() {
        val result = ContactsHelper.parseBirthday("--09-20", "Diana", referenceDate)
        assertNotNull(result)
        assertEquals("Sep 20", result?.birthdayDate)
        assertEquals(50, result?.daysRemaining)
        assertNull(result?.nextAge)
    }

    @Test
    fun `parseBirthday with compact yyyyMMdd format`() {
        val result = ContactsHelper.parseBirthday("19881225", "Evan", referenceDate)
        assertNotNull(result)
        assertEquals("Dec 25", result?.birthdayDate)
        assertEquals(146, result?.daysRemaining)
        assertEquals(38, result?.nextAge)
    }

    @Test
    fun `parseBirthday with slash format dd-MM-yyyy`() {
        val result = ContactsHelper.parseBirthday("25/12/1988", "Frank", referenceDate)
        assertNotNull(result)
        assertEquals("Dec 25", result?.birthdayDate)
        assertEquals(146, result?.daysRemaining)
    }

    @Test
    fun `parseBirthday with invalid string returns null`() {
        assertNull(ContactsHelper.parseBirthday("invalid-date", "Test", referenceDate))
        assertNull(ContactsHelper.parseBirthday("", "Test", referenceDate))
    }
}
