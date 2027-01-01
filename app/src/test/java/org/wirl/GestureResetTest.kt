package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureResetTest {
    @Test fun resetReturnsToIdleSoTheNextTapStartsARecording() {
        val gestures = GestureMachine()
        assertEquals(GestureAction.StartRecording, gestures.onTap())
        gestures.reset()
        assertEquals(GestureMachine.Mode.IDLE, gestures.mode)
        assertEquals(GestureAction.StartRecording, gestures.onTap())
    }
}
