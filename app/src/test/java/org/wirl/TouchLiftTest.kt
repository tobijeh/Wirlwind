package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchLiftTest {
    private fun type(lift: TouchLift, offset: Float, times: Int) = repeat(times) {
        lift.touched(offset)
        lift.keyed(delete = false)
    }

    @Test fun settlesOnWhereThisPersonLands() {
        val lift = TouchLift()
        type(lift, 0.42f, 400)
        assertEquals(0.42f, lift.value, 0.01f)
    }

    @Test fun theTopThirdOfAKeyAlwaysTypesTheKeyAbove() {
        val centred = TouchLift()
        type(centred, 0.05f, 400)
        assertEquals("touches in the middle never shrink it below a third", TouchLift.MIN, centred.value, 0.0001f)
        assertEquals("an old saved value below a third is raised", TouchLift.MIN, TouchLift(0.02f).value, 0.0001f)
    }

    @Test fun theBottomRowIsNeverLifted() {
        // Rows 100 px tall, the space row starting at 300: a touch on the top part of the space bar stays on it.
        assertEquals(0f, TouchLift.liftFor(y = 305f, full = 33f, bottomRowTop = 300f), 0.001f)
        assertEquals(0f, TouchLift.liftFor(y = 390f, full = 33f, bottomRowTop = 300f), 0.001f)
        // The letter rows above still are: the bottom of C, just above the space bar, moves up a third of a row.
        assertEquals(33f, TouchLift.liftFor(y = 295f, full = 33f, bottomRowTop = 300f), 0.001f)
        // Never above the top row.
        assertEquals(9f, TouchLift.liftFor(y = 10f, full = 33f, bottomRowTop = 300f), 0.001f)
    }

    @Test fun aLetterDeletedStraightAwayTeachesNothing() {
        val lift = TouchLift()
        repeat(300) {
            lift.touched(0.4f)
            lift.keyed(delete = false)
            lift.keyed(delete = true)
        }
        assertEquals(TouchLift.START, lift.value, 0.0001f)
    }

    @Test fun staysWithinBoundsAndIgnoresWildTouches() {
        val lift = TouchLift()
        type(lift, 0.9f, 300)
        assertEquals(TouchLift.START, lift.value, 0.0001f)
        type(lift, -0.45f, 600)
        assertEquals(TouchLift.MIN, lift.value, 0.0001f)
    }

    @Test fun asksToBeSavedNowAndThen() {
        val lift = TouchLift()
        type(lift, 0.4f, TouchLift.SAVE_EVERY)
        assertFalse("the first letter's sample waits for the next key", lift.takeSave())
        type(lift, 0.4f, 1)
        assertTrue(lift.takeSave())
        assertFalse(lift.takeSave())
    }
}
