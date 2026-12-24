package de.couchbrowser.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InputMappingTest {

    @Test
    fun colorButtonsMapToExpectedActions() {
        assertEquals(ColorAction.MENU, InputMapping.colorAction(183))
        assertEquals(ColorAction.RELOAD, InputMapping.colorAction(184))
        assertEquals(ColorAction.NAV_MODE, InputMapping.colorAction(185))
        assertEquals(ColorAction.PLAYER, InputMapping.colorAction(186))
        assertNull(InputMapping.colorAction(19))
    }
}
