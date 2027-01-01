package org.wirl

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureMachineTest {
    @Test fun tapStartsThenStopsDictation() {
        val machine = GestureMachine()
        assertEquals(GestureAction.StartRecording, machine.onTap())
        assertEquals(GestureMachine.Mode.RECORDING, machine.mode)
        assertEquals(GestureAction.StopRecording, machine.onTap())
        assertEquals(GestureMachine.Mode.PROCESSING, machine.mode)
    }

    @Test fun tapWhileProcessingIsIgnored() {
        val machine = GestureMachine()
        machine.onTap()
        machine.onTap()
        assertEquals(GestureAction.Ignore, machine.onTap())
    }

    @Test fun finishReturnsToIdleSoTheNextTapStartsAgain() {
        val machine = GestureMachine()
        machine.onTap()
        machine.onTap()
        machine.finish()
        assertEquals(GestureMachine.Mode.IDLE, machine.mode)
        assertEquals(GestureAction.StartRecording, machine.onTap())
    }
}
