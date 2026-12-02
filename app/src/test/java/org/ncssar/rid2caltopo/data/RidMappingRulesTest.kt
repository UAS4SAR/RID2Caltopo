package org.ncssar.rid2caltopo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale

class RidMappingRulesTest {
    @Test
    fun samePilotCanOwnTwoNeoDronesWithDistinctModelDescriptions() {
        val first = EditableRidMapping("RID1", "", "1sar7", "DJI Neo")
        val second = EditableRidMapping("RID2", "", "1sar7", "DJI Neo - 2")
        assertTrue(RidMappingRules.validateEntry("", second, listOf(first), false).isEmpty())
        assertTrue(first.mappedId() != second.mappedId())
        val duplicate = second.copy(ownerCallsign = " 1SAR7 ", model = " dji neo ")
        assertTrue(RidMappingRules.validateEntry("", duplicate, listOf(first), false)
            .contains("Model must be unique for this owner callsign."))
    }

    @Test
    fun acceptsPilotNamesAndArbitraryCallsignsAndPreservesExplicitValues() {
        for (pilot in listOf("SAR7", "Ken Taylor", "Alpha-2", "O'Neil", "1 SAR 7", "山田 太郎")) {
            val mapping = EditableRidMapping("RID1", "", pilot, "Mini 4 Pro")
            assertTrue(RidMappingRules.validateEntry("", mapping, emptyList(), false).isEmpty())
            assertEquals(pilot, RidMappingRules.resolveOwnerFields("", pilot, pilot, mapping.mappedId(), mapping.model, mapping.remoteId).ownerCallsign)
        }
    }

    @Test
    fun standaloneMappingAcceptsBlankOrganizationButManagedMappingRequiresIt() {
        val mapping = EditableRidMapping("1581F8HGX1234567890", "", "1SAR7", "DJI Mini 4 Pro")
        for (organization in listOf("", "  ")) {
            assertTrue(RidMappingRules.validateEntry(organization, mapping, emptyList(), requireOrganization = false).isEmpty())
            assertTrue(RidMappingRules.validate(organization, listOf(mapping), requireOrganization = false).isEmpty())
            assertEquals(listOf("Organization is required."), RidMappingRules.validateEntry(organization, mapping, emptyList(), requireOrganization = true))
            assertEquals(listOf("Organization is required."), RidMappingRules.validate(organization, listOf(mapping), requireOrganization = true))
        }
        assertEquals("1SAR7DjMn4Pr", mapping.mappedId())
    }

    @Test
    fun standaloneMappingStillRequiresValidAircraftFieldsAndRejectsDuplicates() {
        val invalid = EditableRidMapping("BAD-RID", "", "", "")
        val errors = RidMappingRules.validateEntry("", invalid, emptyList(), requireOrganization = false)
        assertTrue(errors.contains("Remote ID must contain only A-Z and 0-9."))
        assertTrue(errors.contains("Pilot callsign or name is required."))
        assertTrue(errors.contains("Model is required."))
        val valid = EditableRidMapping("RID1", "", "1SAR7", "DJI Mini 4 Pro")
        val duplicates = RidMappingRules.validateEntry("", valid, listOf(valid), requireOrganization = false)
        assertTrue(duplicates.contains("Remote ID is already listed."))
        assertTrue(duplicates.contains("Model must be unique for this owner callsign."))
    }

    @Test
    fun singleEditIgnoresInvalidLegacyEntriesButStillChecksDuplicates() {
        val valid = EditableRidMapping("RID1", "Owner", "1SAR7", "Model")
        val invalid = EditableRidMapping("RID2", "Legacy", "Legacy", "Other", AircraftReadiness(accessories = listOf(AircraftAccessory("battery", "", null))))
        assertTrue(RidMappingRules.validateEntry("SAR", valid, listOf(invalid)).isEmpty())
        assertTrue(RidMappingRules.validateEntry("SAR", invalid, listOf(valid)).isNotEmpty())
        val duplicates = RidMappingRules.validateEntry("SAR", valid, listOf(valid))
        assertTrue(duplicates.contains("Remote ID is already listed."))
        assertTrue(duplicates.contains("Model must be unique for this owner callsign."))
    }

    @Test
    fun resolveOwnerFields_repairsLegacyTeamOwnerWhenNameIsMissing() {
        val fields = RidMappingRules.resolveOwnerFields(
            ownerName = "",
            ownerCallsign = "NCSSAR Team",
            legacyOwner = "NCSSAR Team",
            mappedId = "1sar1001DjAvt2-01",
            model = "DJI Avata2",
            remoteId = "1581F6W8W258F0022EZZ"
        )

        assertEquals("NCSSAR Team", fields.ownerName)
        assertEquals("1sar1001-01", fields.ownerCallsign)
    }

    @Test
    fun validate_acceptsTeamCallsignSuffix() {
        val mapping = EditableRidMapping(
            remoteId = "1581F6W8W258F0022EZZ",
            ownerName = "NCSSAR Team",
            ownerCallsign = "1SAR1001-01",
            model = "DJI Avata2"
        )

        assertTrue(RidMappingRules.validate("NCSSAR", listOf(mapping)).isEmpty())
    }

    @Test
    fun acceptsValidMappingAndDerivesMappedId() {
        val mapping = EditableRidMapping(
            remoteId = "1581F8HGX1234567890",
            ownerName = "Jerry Example",
            ownerCallsign = "1SAR7",
            model = "DJI Matrice 4TD"
        )
        assertTrue(RidMappingRules.validate("NCSSAR", listOf(mapping)).isEmpty())
        assertEquals("1SAR7DjMtrc4td", mapping.mappedId())
    }

    @Test
    fun rejectsInvalidRidCallsignAndDuplicateOwnerModel() {
        val mappings = listOf(
            EditableRidMapping("BAD-RID", "", "", "DJI Mini 4 Pro"),
            EditableRidMapping("1581F6Z9C123", "", "", "DJI Mini 4 Pro")
        )
        val errors = RidMappingRules.validate("NCSSAR", mappings).joinToString("\n")
        assertTrue(errors.contains("only A-Z and 0-9"))
        assertTrue(errors.contains("Pilot callsign or name is required."))
        assertTrue(errors.contains("unique for this owner callsign"))
    }
    @Test fun openingExistingAircraftDoesNotAppendAnotherDraft() {
        assertEquals(false, RidMappingRules.shouldAddInitialAircraft(" rid123 ", listOf("RID123")))
        assertEquals(true, RidMappingRules.shouldAddInitialAircraft("RID456", listOf("RID123")))
        assertEquals(false, RidMappingRules.shouldAddInitialAircraft(" ", emptyList()))
    }

    private data class DisplayRow(val owner: String, val remoteId: String, val designator: String = "")

    private fun displayOrder(rows: List<DisplayRow>, locale: Locale = Locale.US): List<DisplayRow> =
        RidMappingRules.sortedForDisplay(
            rows,
            locale,
            ownerName = { it.owner },
            remoteId = { it.remoteId },
            designator = { it.designator },
        )

    private fun usCollator(): Collator =
        (Collator.getInstance(Locale.US).clone() as Collator).apply { strength = Collator.SECONDARY }

    @Test
    fun sortedForDisplay_ordersOwnersCaseInsensitivelyAndTrims() {
        val rows = listOf(
            DisplayRow("  bob ", "1"),
            DisplayRow("Alice", "2"),
            DisplayRow("carol", "3"),
        )
        assertEquals(listOf("Alice", "bob", "carol"), displayOrder(rows).map { it.owner.trim() })
        assertEquals(listOf("  bob ", "Alice", "carol"), rows.map { it.owner })
    }

    @Test
    fun sortedForDisplay_putsBlankOwnersLastAndOrdersBlanksByRemoteId() {
        val rows = listOf(
            DisplayRow("   ", "rid-b"),
            DisplayRow("Zoe", "1"),
            DisplayRow("", "RID-A"),
            DisplayRow(" \n\t ", "rid-c"),
            DisplayRow("Amy", "2"),
            DisplayRow("  Zoe  ", "0"),
        )
        val sorted = displayOrder(rows)
        assertEquals(listOf("2", "0", "1", "RID-A", "rid-b", "rid-c"), sorted.map { it.remoteId })
        val firstBlank = sorted.indexOfFirst { it.owner.trim().isEmpty() }
        assertTrue(firstBlank > 0)
        assertTrue(sorted.drop(firstBlank).all { it.owner.trim().isEmpty() })
        assertTrue(sorted.take(firstBlank).all { it.owner.trim().isNotEmpty() })
        assertEquals(listOf("   ", "Zoe", "", " \n\t ", "Amy", "  Zoe  "), rows.map { it.owner })
    }

    @Test
    fun sortedForDisplay_tieBreaksRemoteIdWithTheSameCaseInsensitiveCollator() {
        val collator = usCollator()
        val ordered = displayOrder(listOf(
            DisplayRow("Ann", "id-2"),
            DisplayRow("Ann", "ID-10"),
        ))
        val comparison = collator.compare("id-2", "ID-10")
        if (comparison < 0) {
            assertEquals(listOf("id-2", "ID-10"), ordered.map { it.remoteId })
        } else if (comparison > 0) {
            assertEquals(listOf("ID-10", "id-2"), ordered.map { it.remoteId })
        } else {
            assertEquals(listOf("id-2", "ID-10"), ordered.map { it.remoteId })
        }
        val flipped = displayOrder(listOf(
            DisplayRow("Ann", "ID-2"),
            DisplayRow("Ann", "id-10"),
        ))
        assertEquals(ordered.map { it.remoteId.lowercase(Locale.US) }, flipped.map { it.remoteId.lowercase(Locale.US) })
        assertEquals(0, collator.compare("id-2", "ID-2"))
        val sameRemoteDifferentCase = displayOrder(listOf(
            DisplayRow("Ann", "id-2", "zeta"),
            DisplayRow("ann", "ID-2", "alpha"),
        ))
        val designatorComparison = collator.compare("zeta", "alpha")
        val expectedDesignators = if (designatorComparison <= 0) listOf("zeta", "alpha") else listOf("alpha", "zeta")
        assertEquals(expectedDesignators, sameRemoteDifferentCase.map { it.designator })
    }

    @Test
    fun sortedForDisplay_keepsInputOrderWhenOwnerRemoteIdAndDesignatorMatch() {
        val rows = listOf(
            DisplayRow("Sam", "RID", "one"),
            DisplayRow("sam", "rid", "ONE"),
            DisplayRow(" SAM ", "Rid", "One"),
        )
        assertEquals(rows, displayOrder(rows))
    }

    @Test
    fun sortedForDisplay_emptyListStaysEmpty() {
        assertEquals(emptyList<DisplayRow>(), displayOrder(emptyList()))
    }

    @Test
    fun sortedForDisplay_neverPlacesANamedOwnerAfterABlankOwner() {
        val rows = listOf(
            DisplayRow("", "Z"),
            DisplayRow(" ", "A"),
            DisplayRow("nina", "1"),
            DisplayRow("\t", "M"),
            DisplayRow("Omar", "2"),
        )
        val sorted = displayOrder(rows)
        val firstBlank = sorted.indexOfFirst { it.owner.trim().isEmpty() }
        assertEquals(listOf("nina", "Omar"), sorted.take(firstBlank).map { it.owner })
        assertTrue(sorted.drop(firstBlank).all { it.owner.trim().isEmpty() })
    }

}
