package ai.jarvis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TextInputV33Test {

    // ---- bug A: «۰۹۳۷۳۱۱۷۸۸۸» was typed with Persian digits → "Their phone number isn't valid"
    @Test fun `persian and arabic digits become ascii`() {
        assertEquals("09373117888", Digits.toAscii("۰۹۳۷۳۱۱۷۸۸۸"))
        assertEquals("0912", Digits.toAscii("٠٩١٢"))
        assertEquals("09373117888", Digits.phone(" ۰۹۳۷ ۳۱۱ ۷۸۸۸ "))
        assertEquals("مامان", Digits.phone("مامان"))
    }

    @Test fun `samsung recipient field gets ascii digits`() {
        // One UI "New conversation" recipient box: plain text input, hint "Enter recipient".
        val numeric = FieldKind.isNumeric(inputType = 1, hint = "Enter recipient", text = null, resId = "com.samsung.android.messaging:id/recipients_editor_to")
        assertTrue(numeric)
        assertEquals("09373117888", FieldKind.textFor("۰۹۳۷۳۱۱۷۸۸۸", numeric))
        assertTrue(FieldKind.isNumeric(3, null, null, null)) // TYPE_CLASS_PHONE
        assertTrue(FieldKind.isNumeric(1, "شماره موبایل", null, null))
    }

    @Test fun `a bare number is ascii even in a plain field, persian words untouched`() {
        assertEquals("09373117888", FieldKind.textFor("۰۹۳۷۳۱۱۷۸۸۸", numericField = false))
        assertEquals("ساعت ۷ میام", FieldKind.textFor("ساعت ۷ میام", numericField = false))
        assertEquals("عرفان", FieldKind.textFor("عرفان", numericField = true))
    }

    // ---- bug B: Enter never submitted the Instagram search
    @Test fun `submit button next to the field is found`() {
        val field = UiNode(editable = true, hint = "Search", l = 100, t = 100, r = 800, b = 180)
        val nodes = listOf(
            UiNode(desc = "Back", clickable = true, l = 0, t = 100, r = 90, b = 180),
            UiNode(desc = "Search", clickable = true, l = 810, t = 100, r = 900, b = 180),
            UiNode(desc = "Send", clickable = true, l = 810, t = 1800, r = 900, b = 1900),
        )
        assertEquals(1, SubmitTargets.pick(nodes, field))
        assertTrue(SubmitTargets.isSubmitLabel("ارسال", null))
        assertTrue(SubmitTargets.isSubmitLabel(null, "com.samsung.android.messaging:id/send_button"))
        assertNull(SubmitTargets.pick(listOf(UiNode(desc = "Back", clickable = true)), field))
    }

    @Test fun `keyboard enter key is found in the ime window`() {
        val keys = listOf(UiNode(desc = "q"), UiNode(desc = "Delete"), UiNode(desc = "Search"))
        assertEquals(2, SubmitTargets.pickImeEnter(keys))
        assertEquals(0, SubmitTargets.pickImeEnter(listOf(UiNode(desc = "Enter"))))
        assertNull(SubmitTargets.pickImeEnter(listOf(UiNode(desc = "a"))))
    }

    // ---- dialog OK: «OK» / «تأیید» must be tappable by text
    @Test fun `dialog buttons match by text with persian variants and synonyms`() {
        assertEquals(3, LabelMatch.score("OK", "ok"))
        assertEquals(3, LabelMatch.score("تأیید", "تایید"))
        assertEquals(3, LabelMatch.score("تاييد", "تأیید")) // Arabic yeh
        assertTrue(LabelMatch.score("OK", "OK") > LabelMatch.score("Bookmark", "ok"))
        assertTrue("تایید" in LabelMatch.alternatives("OK").map { LabelMatch.norm(it) })
        assertTrue("ok" in LabelMatch.alternatives("تأیید").map { LabelMatch.norm(it) })
    }

    // ---- bug 4: «علی احمدی رو پاک کن» — the recipient chip must really go
    @Test fun `a recipient chip left in the field means not empty`() {
        val field = UiNode(editable = true, text = "", hint = "Enter recipient", l = 120, t = 200, r = 900, b = 280)
        val container = listOf(
            UiNode(text = "To", l = 0, t = 200, r = 110, b = 280),
            UiNode(text = "علی احمدی", clickable = true, l = 120, t = 205, r = 400, b = 275),
            UiNode(desc = "Remove", clickable = true, l = 400, t = 205, r = 440, b = 275),
            field,
        )
        val chips = FieldClear.chips(container, field)
        assertEquals(listOf("علی احمدی"), chips)
        assertFalse(FieldClear.isEmpty(field.text, field.hint, chips))
        assertTrue(FieldClear.isRemoveButton(container[2]))
        assertTrue(FieldClear.isEmpty("Enter recipient", "Enter recipient", emptyList()), "a shown hint is not text")
    }

    @Test fun `typed text is verified with digits folded`() {
        assertTrue(FieldClear.holds("09373117888", "۰۹۳۷۳۱۱۷۸۸۸"))
        assertTrue(FieldClear.holds("عرفان", "عرفان"))
        assertFalse(FieldClear.holds("", "عرفان"))
    }
}
