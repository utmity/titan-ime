package dev.utmity.titanime

import org.junit.Assert.*
import org.junit.Test

class VoiceSessionGateTest {
    @Test fun duplicateResultCannotInsertTwice() {
        val gate = VoiceSessionGate(); val token = gate.token()
        assertTrue(gate.consume(token)); assertFalse(gate.consume(token))
    }
    @Test fun cancellationInvalidatesOldResultWithoutInvalidatingNewSession() {
        val gate = VoiceSessionGate(); val old = gate.token()
        gate.invalidate(); val next = gate.token()
        assertFalse(gate.consume(old)); assertTrue(gate.consume(next))
    }
    @Test fun staleConsumeDoesNotInvalidateCurrentSession() {
        val gate = VoiceSessionGate(); val stale = gate.token()
        gate.invalidate(); val current = gate.token()
        assertFalse(gate.consume(stale))
        assertTrue(gate.accepts(current))
        assertTrue(gate.consume(current))
    }
    @Test fun invalidationRejectsEveryEarlierToken() {
        val gate = VoiceSessionGate(); val first = gate.token()
        gate.invalidate(); val second = gate.token()
        gate.invalidate(); val third = gate.token()
        assertFalse(gate.accepts(first))
        assertFalse(gate.accepts(second))
        assertTrue(gate.accepts(third))
    }
}
