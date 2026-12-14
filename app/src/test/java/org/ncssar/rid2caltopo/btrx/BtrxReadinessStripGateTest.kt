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
        assertFalse(BtrxReadinessStripGate.show(setUp = false, detected = true, choiceApproved = true, linkReady = true))
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = false, choiceApproved = true, linkReady = true))
        assertFalse(c.deskPodFoundThisSession())
        c.noteDeskPodDetected()
        assertTrue(BtrxReadinessStripGate.show(setUp = true, detected = c.deskPodFoundThisSession(), choiceApproved = true, linkReady = false))
        c.resetForTest()
        // Build 483: READY alone is a phase change and does not count as a Desk Pod seen.
        c.onLinkPhase(LinkPhase.READY)
        assertFalse(c.deskPodFoundThisSession())
        assertTrue(c.deskPodSeenThisSession())
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = c.deskPodFoundThisSession(), choiceApproved = true, linkReady = true))
        c.forgetSession()
        assertFalse(c.deskPodFoundThisSession())
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = c.deskPodFoundThisSession(), choiceApproved = true, linkReady = true))
    }
}
