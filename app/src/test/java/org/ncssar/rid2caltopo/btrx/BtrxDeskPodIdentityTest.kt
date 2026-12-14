package org.ncssar.rid2caltopo.btrx

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase

class BtrxDeskPodIdentityTest {
    private val desk = BtrxProtocol.ROLE_DESK_POD

    @Before fun setUp() = BtrxRadioCoordinator.resetForTest()
    @After fun tearDown() = BtrxRadioCoordinator.resetForTest()

    @Test
    fun scanResultCountsWhenItIsTheRememberedOrApprovedDeskPod() {
        assertTrue(BtrxDeskPodIdentity.scanResultIsDeskPod("AA:BB:CC:DD:EE:01", "Meshtastic_1234", listOf(null, "aa:bb:cc:dd:ee:01")))
        assertTrue(BtrxDeskPodIdentity.scanResultIsDeskPod("AA:BB:CC:DD:EE:02", null, listOf("AA:BB:CC:DD:EE:02")))
    }

    @Test
    fun scanResultCountsWhenTheNameStartsWithBtrxDesk() {
        assertTrue(BtrxDeskPodIdentity.scanResultIsDeskPod("AA:BB:CC:DD:EE:03", "BTRXDesk_a1b2", listOf(null)))
        assertTrue(BtrxDeskPodIdentity.nameIsDeskPod(" btrxdesk_ffff"))
    }

    @Test
    fun anyOtherMeshtasticRadioDoesNotCountFromTheScan() {
        assertFalse(BtrxDeskPodIdentity.scanResultIsDeskPod("AA:BB:CC:DD:EE:04", "Meshtastic_9999", listOf("AA:BB:CC:DD:EE:01", null)))
        assertFalse(BtrxDeskPodIdentity.scanResultIsDeskPod("AA:BB:CC:DD:EE:04", null, listOf(null)))
        assertFalse(BtrxDeskPodIdentity.nameIsDeskPod("My BTRXDesk_ radio"))
        assertFalse(BtrxDeskPodIdentity.nameIsDeskPod(""))
    }

    @Test
    fun frameConfirmsOnlyWhenReadyFromTheConnectedNodeWithRoleDeskPod() {
        assertTrue(BtrxDeskPodIdentity.confirmedByFrame(ready = true, fromConnectedNode = true, role = desk))
        assertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready = false, fromConnectedNode = true, role = desk))
        assertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready = true, fromConnectedNode = false, role = desk))
        assertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready = true, fromConnectedNode = true, role = 1))
        assertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready = true, fromConnectedNode = true, role = null))
        assertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready = true, fromConnectedNode = true, role = desk, faultedDronePod = true))
    }

    @Test
    fun connectAttemptGattOpenAndPhaseChangesDoNotCount() {
        for (p in listOf(LinkPhase.SCANNING, LinkPhase.BONDING, LinkPhase.CONNECTING, LinkPhase.CONFIGURING, LinkPhase.READY, LinkPhase.RETRY_WAIT)) {
            BtrxRadioCoordinator.onLinkPhase(p)
            assertFalse(p.name, BtrxRadioCoordinator.deskPodFoundThisSession())
        }
        BtrxRadioCoordinator.onGattOpen(true)
        assertFalse(BtrxRadioCoordinator.deskPodFoundThisSession())
        // Only an identified Desk Pod sets the flag; forget clears it.
        BtrxRadioCoordinator.noteDeskPodDetected()
        assertTrue(BtrxRadioCoordinator.deskPodFoundThisSession())
        BtrxRadioCoordinator.forgetSession()
        assertFalse(BtrxRadioCoordinator.deskPodFoundThisSession())
    }
}
