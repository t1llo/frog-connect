package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillLayoutTest {
    @Test fun chipSitsInGboardsSlotOnTheStripRow() {
        // 1080 px at density 3: the strip starts at y 1515 and its content row is centred 65.5 px
        // below; Gboard's password chip (like the clip chip) spans y 1533 to 1628, 96 px tall.
        val top = AutofillLayout.chipTop(KeyboardGeometry.STRIP_ROW_CENTER_DP * 3f, 96)
        assertEquals(1533, 1515 + top)
        assertEquals(1628, 1515 + top + 96 - 1)
    }

    @Test fun chipStaysCentredAtOtherDensities() {
        // 2.625 (a 411 dp phone): row centre 57.3 px, chip 84 px.
        assertEquals(15, AutofillLayout.chipTop(KeyboardGeometry.STRIP_ROW_CENTER_DP * 2.625f, 84))
    }

    @Test fun dockedRowKeepsItsSizeAndInset() {
        // extras_autofill docked at 1080 px: a 96 px chip, 138 px in from each side, up to 804 px wide.
        assertEquals(96, AutofillLayout.chipHeight(3f, 1f))
        assertEquals(138, AutofillLayout.side(3f, 1f))
        assertEquals(804, AutofillLayout.maxChipWidth(1080, 3f, 1f))
    }

    @Test fun floatingRowFitsTheCardAndScalesWithItsControls() {
        // The floating card is 743 px wide with its controls at 80 / 102 (Gboard's 75 px chip): the row
        // sits between the scaled side buttons, so "demo@frog.example" is no longer cut by the card.
        val k = FloatingGeometry.BAR_CONTROL_SCALE
        assertEquals(75, AutofillLayout.chipHeight(3f, k))
        assertEquals(108, AutofillLayout.side(3f, k))
        assertEquals(743 - 2 * 108, AutofillLayout.maxChipWidth(743, 3f, k))
        // Never wider than the strip it sits in.
        assertTrue(AutofillLayout.maxChipWidth(743, 3f, k) + 2 * AutofillLayout.side(3f, k) <= 743)
    }

    @Test fun aPasswordFieldsRowReachesCloserToTheEdges() {
        // No side buttons in a password field (StripModeRules.showsSideButtons): a 4 dp inset there.
        assertEquals(4f, AutofillLayout.side(passwordField = true), 0f)
        assertEquals(46f, AutofillLayout.side(passwordField = false), 0f)
        assertEquals(12, AutofillLayout.side(3f, 1f, passwordField = true))
        assertEquals(138, AutofillLayout.side(3f, 1f, passwordField = false))
        // The request still caps a login at 320 dp, now of the wider row.
        assertEquals(960, AutofillLayout.maxChipWidth(1080, 3f, 1f, passwordField = true))
        assertEquals(804, AutofillLayout.maxChipWidth(1080, 3f, 1f, passwordField = false))
    }

    @Test fun loginChipInsetsMatchTheClipChips() {
        // 3 px per dp: 16 px before the key icon (was 36), 6 px after it (was 18), 27 px after the text
        // (was 36). With the icon's and the text's own insets: 21, 26 and 40 px, the clip chip's.
        assertEquals(16, AutofillLayout.px(AutofillLayout.CHIP_START_DP, 3f, 1f))
        assertEquals(6, AutofillLayout.px(AutofillLayout.ICON_END_DP, 3f, 1f))
        assertEquals(27, AutofillLayout.px(AutofillLayout.CHIP_END_DP, 3f, 1f))
        val before = 36 + 18 + 36
        val after = AutofillLayout.px(AutofillLayout.CHIP_START_DP, 3f, 1f) +
            AutofillLayout.px(AutofillLayout.ICON_END_DP, 3f, 1f) + AutofillLayout.px(AutofillLayout.CHIP_END_DP, 3f, 1f)
        // The r18c demo login was 585 px wide (x 445 to 1029): now 544.
        assertEquals(41, before - after)
        // Scaled like the chip one-handed and floating.
        val k = FloatingGeometry.BAR_CONTROL_SCALE
        assertEquals((16f / 3f * 3f * k).let { Math.round(it) }, AutofillLayout.px(AutofillLayout.CHIP_START_DP, 3f, k))
        assertTrue(AutofillLayout.px(AutofillLayout.CHIP_END_DP, 3f, k) < 27)
    }

    @Test fun theLeadingChipAndTheLoginsAreCentredAsAGroup() {
        // extras_autofill: the masked clip chip, the 24 px gap, then the 544 px login, centred on 1080 px.
        assertEquals(71, AutofillLayout.rowStart(1080, intArrayOf(370, 544), 24, 12))
        // Frog's 14-dot chip is 372 px (Gboard's x 354 to 725): the group starts at x 70.
        assertEquals(70, AutofillLayout.rowStart(1080, intArrayOf(372, 544), 24, 12))
        assertEquals(70, AutofillLayout.rowStart(1080, 372 + 24 + 544, 12))
        // A login alone stays where it was: centred.
        assertEquals((1080 - 544) / 2, AutofillLayout.rowStart(1080, intArrayOf(544), 24, 12))
        // Too wide for the strip: from the row's inset, scrolling from there.
        assertEquals(12, AutofillLayout.rowStart(1080, intArrayOf(370, 700), 24, 12))
        assertEquals(138, AutofillLayout.rowStart(1080, intArrayOf(389, 584), 24, 138))
    }

    @Test fun aLoginFitsBesideTheLeadingChipInAnEmailField() {
        // Side buttons stay in a username or email field: a 804 px row. With the widest clip chip (389 px)
        // leading it, a login may be no wider than what is left after the chip and its 24 px gap, so the
        // first login is never cut by the row's end.
        assertEquals(24, AutofillLayout.gap(3f, 1f))
        val login = AutofillLayout.maxChipWidth(1080, 3f, 1f, passwordField = false, leadPx = 389)
        assertEquals(804 - 389 - 24, login)
        val side = AutofillLayout.side(3f, 1f, passwordField = false)
        val start = AutofillLayout.rowStart(1080, intArrayOf(389, login), 24, side)
        assertTrue(start >= side)
        assertTrue(start + 389 + 24 + login <= 1080 - side)
        // No chip: the whole row, as before.
        assertEquals(804, AutofillLayout.maxChipWidth(1080, 3f, 1f, passwordField = false, leadPx = 0))
        // A password field's masked chip leaves the 544 px demo login its size (1056 - 372 - 24 = 660).
        assertEquals(660, AutofillLayout.maxChipWidth(1080, 3f, 1f, passwordField = true, leadPx = 372))
        // Never under 48 dp, however wide the chip (it then scrolls).
        assertEquals(144, AutofillLayout.maxChipWidth(743, 3f, 1f, passwordField = false, leadPx = 389))
    }

    @Test fun theRowSitsOnTheRowsTheStripDrawsItsChipOn() {
        // The leading chip is drawn by the strip's renderer inside the row's cell: the row's band must be
        // the CHIP mode's chip band, or its face would be cut. Docked, one-handed and floating at 3x, and
        // docked on a 411 dp phone.
        val docked = KeyboardGeometry.STRIP_ROW_CENTER_DP * 3f
        val cases = listOf(
            Triple(3f, docked, 1f),
            Triple(3f, OneHandedGeometry.barRowCenter(docked, oneHanded = true), OneHandedGeometry.STRIP_CONTROL_SCALE),
            Triple(3f, FloatingGeometry.BAR_ROW_CENTER_REF * FloatingGeometry.unit(3f, 360f), FloatingGeometry.BAR_CONTROL_SCALE),
            Triple(2.625f, KeyboardGeometry.STRIP_ROW_CENTER_DP * 2.625f, 1f),
        )
        for ((density, rowCenter, scale) in cases) {
            val g = StripGeometry(1080f, 156f, density, 1f, rowCenter, 6f, controlScale = scale)
            val h = AutofillLayout.chipHeight(density, scale)
            assertEquals("top at $rowCenter x $scale", g.chipTop.toInt(), AutofillLayout.chipTop(rowCenter, h))
            assertEquals("height at $rowCenter x $scale", (g.chipBottom - g.chipTop).toInt(), h)
        }
    }

    @Test fun chipTextIsTheClipChipsStyleInAFamilyTheServiceCanResolve() {
        // The clip chip's 14.9 sp.
        assertEquals(StripGeometry.CHIP_TEXT_SP, AutofillLayout.TITLE_SP, 0f)
        assertEquals(14.9f, AutofillLayout.TITLE_SP, 0f)
        // Google Sans Text where the phone has it (the clip chip's face on a Pixel), else the system
        // sans: the service cannot load Frog's bundled faces.
        assertEquals("google-sans-text", AutofillLayout.chipFamily(systemHasClipChipFace = true))
        assertEquals("sans-serif", AutofillLayout.chipFamily(systemHasClipChipFace = false))
    }

    @Test fun theRequestIsSizedForTheFieldInputStartsIn() {
        // The request comes as input starts, before the strip is set up for the field: the password
        // field's login is sized without side buttons even while the strip still holds the text field.
        val text = StripModeRules.FieldInfo(android.text.InputType.TYPE_CLASS_TEXT)
        val password = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertTrue(AutofillLayout.requestField(password, text).password)
        assertEquals(StripModeRules.FieldInfo(password), AutofillLayout.requestField(password, text))
        // No field started (no EditorInfo yet): the strip's own.
        assertEquals(text, AutofillLayout.requestField(null, text))
    }

    @Test fun aKnownRequestIsSizedForTheFieldItStarts() {
        val text = StripModeRules.FieldInfo(android.text.InputType.TYPE_CLASS_TEXT)
        val email = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val password = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        // The password field starting (its own EditorInfo, the strip still the email's): its 4 dp insets
        // and the masked chip (371 px) leading: 1080 - 2 x 12 - 371 - 24.
        val inPassword = AutofillLayout.requestSizing(known = true, started = password, shown = StripModeRules.FieldInfo(email))
        assertEquals(AutofillLayout.RequestSizing(passwordField = true, masked = true), inPassword)
        assertEquals(661, AutofillLayout.maxChipWidth(1080, 3f, 1f, inPassword.passwordField, leadPx = 371))
        // The email field starting: its side buttons and the 389 px clip chip leave 391, as before.
        val inEmail = AutofillLayout.requestSizing(known = true, started = email, shown = text)
        assertEquals(AutofillLayout.RequestSizing(passwordField = false, masked = false), inEmail)
        assertEquals(391, AutofillLayout.maxChipWidth(1080, 3f, 1f, inEmail.passwordField, leadPx = 389))
        // The field the strip is already set up for: masked as the strip masks it (a number password).
        val pin = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val inPin = AutofillLayout.requestSizing(true, pin, StripModeRules.FieldInfo(pin), shownMasked = true)
        assertEquals(AutofillLayout.RequestSizing(passwordField = false, masked = true), inPin)
        // No EditorInfo: the strip's own field.
        assertEquals(inEmail, AutofillLayout.requestSizing(true, null, StripModeRules.FieldInfo(email)))
    }

    @Test fun aRequestThatCannotTellItsFieldIsSizedForAPasswordField() {
        // r20c extras_autofill: the request ran while the playground's text field was still the started
        // one (the relaunched playground's password field has its view id), so it got that field's insets
        // and lead: 391 px, 'demo@fro...'. Now the field cannot be told, so it gets the password budget.
        val email = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val stale = AutofillLayout.requestSizing(known = false, started = email, shown = StripModeRules.FieldInfo(email))
        assertEquals(AutofillLayout.PASSWORD_REQUEST, stale)
        assertTrue(stale.passwordField)
        assertTrue(stale.masked)
        assertEquals(661, AutofillLayout.maxChipWidth(1080, 3f, 1f, stale.passwordField, leadPx = 371))
        assertEquals(660, AutofillLayout.maxChipWidth(1080, 3f, 1f, stale.passwordField, leadPx = 372))
        assertEquals(AutofillLayout.PASSWORD_REQUEST, AutofillLayout.requestSizing(false, null, StripModeRules.FieldInfo(0)))
        // The 544 px demo login (r19c, its round 19 paddings) fits whole; the group starts at x 70.
        assertTrue(544 <= AutofillLayout.maxChipWidth(1080, 3f, 1f, stale.passwordField, leadPx = 372))
        assertEquals(70, AutofillLayout.rowStart(1080, 372 + 24 + 544, AutofillLayout.side(3f, 1f, passwordField = true)))
    }
    @Test fun theRequestsStyleKeepsTheLightLook() {
        // The numbers AutofillRow.request asks for, as before they moved here (R24-06): the light look that
        // passes (login 544 px from x 466, right padding 40 px) is unchanged.
        val light = AutofillLayout.chipStyle(3f, 1f, key = 0xFFFFFFFF.toInt(), ink = 0xFF1B1C1F.toInt(), muted = 0xFF5F6368.toInt())
        assertEquals(16, light.padStart)
        assertEquals(27, light.padEnd)
        assertEquals(6, light.iconEnd)
        assertEquals(AutofillLayout.TITLE_SP, light.titleSize, 0f)
        assertEquals(12f, light.subtitleSize, 0f)
        assertEquals(18, light.subtitleStart)
        assertEquals(0xFFFFFFFF.toInt(), light.tint)
        assertEquals(0xFF1B1C1F.toInt(), light.titleColor)
        val size = AutofillLayout.requestSize(1080, 3f, 1f, passwordField = true, leadPx = 372)
        assertEquals(AutofillLayout.RequestSize(minWidth = 144, maxWidth = 660, height = 96), size)
    }

    @Test fun aDarkThemesRequestIsBuiltFromValidNumbers() {
        // (R24-06, H3) The dark pass's request: the same insets and sizes, the dark theme's colours, at
        // every scale the strip's controls take, and before the strip is laid out.
        val ink = 0xFFF1F3F4.toInt()
        val key = 0xFF3C3C3C.toInt()
        val muted = 0xFFA4A5A6.toInt()
        for (scale in floatArrayOf(1f, FloatingGeometry.BAR_CONTROL_SCALE, 0.85f)) {
            for (density in floatArrayOf(2f, 2.625f, 3f, 3.5f)) {
                val dark = AutofillLayout.chipStyle(density, scale, key, ink, muted)
                val light = AutofillLayout.chipStyle(density, scale, 0xFFFFFFFF.toInt(), 0xFF1B1C1F.toInt(), 0xFF5F6368.toInt())
                assertEquals(light.copy(tint = key, titleColor = ink, subtitleColor = muted), dark)
                assertTrue(dark.padStart >= 0 && dark.padEnd >= 0 && dark.iconEnd >= 0 && dark.subtitleStart >= 0)
                assertTrue(dark.titleSize > 0f && dark.subtitleSize > 0f)
                for (strip in intArrayOf(0, 1, 743, 1080, 1440)) {
                    val width = AutofillLayout.requestWidth(strip, 1080, floating = scale != 1f)
                    assertTrue(width > 0)
                    for (password in booleanArrayOf(true, false)) {
                        for (lead in intArrayOf(0, 372, 2000)) {
                            val size = AutofillLayout.requestSize(width, density, scale, password, lead)
                            assertTrue(size.height > 0)
                            assertTrue(size.minWidth in 1..size.maxWidth)
                        }
                    }
                }
            }
        }
    }

    @Test fun aRequestBeforeTheStripIsLaidOutIsSizedForTheScreenOrTheCard() {
        assertEquals(1080, AutofillLayout.requestWidth(0, 1080, floating = false))
        assertEquals(743, AutofillLayout.requestWidth(0, 1080, floating = true))
        assertEquals(1000, AutofillLayout.requestWidth(1000, 1080, floating = true))
    }
}
