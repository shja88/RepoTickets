package com.just4apps.tickets.repo

import com.just4apps.tickets.repo.FieldType.BOOLEAN
import com.just4apps.tickets.repo.FieldType.DATE
import com.just4apps.tickets.repo.FieldType.FLOAT
import com.just4apps.tickets.repo.FieldType.FREE_OPTIONS
import com.just4apps.tickets.repo.FieldType.INT
import com.just4apps.tickets.repo.FieldType.PRE_SELECTED_OPTIONS
import com.just4apps.tickets.repo.FieldType.STRING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldTypeTest {
    /** Stored values of each type, including the extremes */
    private val examples = mapOf(
        INT to listOf("", "0", "5", "-5", "${Long.MAX_VALUE}", "${Long.MIN_VALUE}"),
        FLOAT to listOf("", "0", "0.5", "-0.5", "100", "123456789012345678901234567890.5"),
        STRING to listOf("", "a", "two\nlines", " spaces ", "\"quoted\""),
        BOOLEAN to listOf("", "true", "false"),
        DATE to listOf("", "2026-12-27", "2028-02-29"),
        PRE_SELECTED_OPTIONS to listOf("", "High", "very high"),
        FREE_OPTIONS to listOf("", "High", "very high"),
    )

    @Test
    fun convertedValuesAreValidWithoutChangingThem() {
        assertEquals(FieldType.entries.toSet(), examples.keys)
        for ((from, values) in examples) for (value in values) {
            assertTrue("$from $value", from.isValid(value))
            for (to in from.conversions) assertTrue("$from $value as $to", to.isValid(value))
        }
    }

    @Test
    fun onlyTheAgreedConversionsAreAllowed() {
        assertEquals(
            mapOf(
                INT to setOf(FLOAT, STRING),
                FLOAT to setOf(STRING),
                STRING to emptySet(),
                BOOLEAN to setOf(PRE_SELECTED_OPTIONS, FREE_OPTIONS, STRING),
                DATE to setOf(STRING),
                PRE_SELECTED_OPTIONS to setOf(FREE_OPTIONS, STRING),
                FREE_OPTIONS to setOf(PRE_SELECTED_OPTIONS, STRING),
            ),
            FieldType.entries.associateWith { it.conversions },
        )
        assertEquals(examples.getValue(BOOLEAN).filter { it.isNotEmpty() }, BOOLEAN.optionsAfterConversion)
    }

    @Test
    fun equalInputIsStoredTheSameWay() {
        for (text in listOf("5", " 5 ", "+5", "005", "\u0665")) assertEquals(text, "5", INT.normalize(text))
        assertEquals("0", INT.normalize("-0"))
        for (text in listOf("0.5", "0,5", "00.50", "+0.5", "\u0660,\u0665")) assertEquals(text, "0.5", FLOAT.normalize(text))
        for (text in listOf("100", "100.0", "100,00")) assertEquals(text, "100", FLOAT.normalize(text))
        assertEquals("0", FLOAT.normalize("-0.0"))
        for ((text, stored) in mapOf("0,125" to "0.125", "1,25" to "1.25", "1,2500" to "1.25", "1234,567" to "1234.567", "1.125" to "1.125")) {
            assertEquals(text, stored, FLOAT.normalize(text))
        }
        assertEquals("High", FREE_OPTIONS.normalize(" High "))
        assertEquals("a\nb", STRING.normalize("a\r\nb"))
    }

    @Test
    fun valuesOfAnotherTypeAreRefused() {
        val wrong = mapOf(
            INT to listOf("a", "1.5", "1e5", "9223372036854775808", "1 000", "-"),
            FLOAT to listOf("a", "1e5", "NaN", ".", "1.", ".5", "1,2,3", "1,000", "-12,345", "+123,456", "1,000.5", "1,000,000", "\u0661,\u0660\u0660\u0660"),
            BOOLEAN to listOf("yes", "True", "1"),
            DATE to listOf("2026-02-30", "27.12.2026", "2026-1-5", "+12026-01-05"),
            PRE_SELECTED_OPTIONS to listOf("two\nlines"),
            FREE_OPTIONS to listOf("two\nlines"),
        )
        for ((type, texts) in wrong) for (text in texts) assertNull("$type $text", type.normalize(text))
    }

    @Test
    fun hiddenOptionsStayOnTicketsThatHaveThem() {
        fun field(type: FieldType) = Field(
            "f1",
            Folder.of(
                "f1",
                mapOf(
                    "f1/type" to type.id,
                    "f1/options/${FieldOption.idOf("Low")}/text" to "Low",
                    "f1/options/${FieldOption.idOf("Old")}/text" to "Old",
                    "f1/options/${FieldOption.idOf("Old")}/hidden" to "yes",
                ).mapValues { HashedFile.encode(it.value) },
            ),
        )
        val fixed = field(PRE_SELECTED_OPTIONS)
        assertEquals(listOf(FieldOption("Low", false), FieldOption("Old", true)), fixed.options)
        assertTrue(fixed.accepts("Low"))
        assertTrue(fixed.accepts(""))
        assertFalse(fixed.accepts("Old"))
        assertTrue(fixed.accepts("Old", current = "Old"))
        assertFalse(fixed.accepts("New"))
        assertTrue(field(FREE_OPTIONS).accepts("New"))
    }
}
