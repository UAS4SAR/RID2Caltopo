package org.ncssar.rid2caltopo.btrx

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase

class BtrxReadinessStripGateTest {
    private val c = BtrxRadioCoordinator

    @Before fun setUp() = c.resetForTest()
    @After fun tearDown() = c.resetForTest()

    @Test
    fun stripStaysHiddenUntilADeskPodIsSetUpAndDetected() {
        assertFalse(BtrxReadinessStripGate.show(setUp = false, detected = true))
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = false))
        assertFalse(c.deskPodFoundThisSession())
        c.noteDeskPodDetected()
        assertTrue(BtrxReadinessStripGate.show(setUp = true, detected = c.deskPodFoundThisSession()))
        c.resetForTest()
        c.onLinkPhase(LinkPhase.READY)
        assertTrue(c.deskPodFoundThisSession())
        assertTrue(c.deskPodSeenThisSession())
        assertTrue(BtrxReadinessStripGate.show(setUp = true, detected = c.deskPodFoundThisSession()))
        c.forgetSession()
        assertFalse(c.deskPodFoundThisSession())
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = c.deskPodFoundThisSession()))
    }
}
