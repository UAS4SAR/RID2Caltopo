package org.ncssar.rid2caltopo.data

import java.text.Collator
import java.util.Locale

data class EditableRidMapping(
    val remoteId: String,
    val ownerName: String,
    val ownerCallsign: String,
    val model: String,
    val readiness: AircraftReadiness = AircraftReadiness()
) {
    fun mappedId(): String = CtDroneSpec.BuildMappedId(ownerCallsign, model, remoteId)
}

data class RidMappingOwnerFields(
    val ownerName: String,
    val ownerCallsign: String
)

object RidMappingRules {
    fun shouldAddInitialAircraft(remoteId: String, existingRemoteIds: Collection<String>): Boolean =
        normalizeRemoteId(remoteId).isNotEmpty() && existingRemoteIds.none {
            normalizeRemoteId(it) == normalizeRemoteId(remoteId)
        }

    private val remoteIdPattern = Regex("^[A-Z0-9]+$")
    private val callsignPattern = Regex("^[0-9]+[A-Za-z]+[0-9]+(?:-[0-9]+)?$")
    private val ownerNamePlaceholders = setOf("owner name")
    private val ownerCallsignPlaceholders = setOf("owner callsign")

    fun normalizeRemoteId(value: String): String =
        value.trim().uppercase(Locale.US)

    fun normalizeOrganization(value: String): String = value.trim()

    fun resolveOwnerFields(
        ownerName: String?,
        ownerCallsign: String?,
        legacyOwner: String?,
        mappedId: String,
        model: String,
        remoteId: String
    ): RidMappingOwnerFields {
        val explicitName = ownerName.cleanUnlessPlaceholder(ownerNamePlaceholders)
        val explicitCallsign = ownerCallsign.cleanUnlessPlaceholder(ownerCallsignPlaceholders)
        val legacy = legacyOwner?.trim().orEmpty()
        val derivedCallsign = CtDroneSpec.GuessPilotCallsign(mappedId, model, remoteId)

        // Explicit modern values may be a name or any callsign. Pattern matching
        // is only a heuristic for ambiguous legacy owner fields.
        val legacyTeamOwnerInCallsign = explicitName.isEmpty() && explicitCallsign == legacy &&
            explicitCallsign.isNotEmpty() && !looksLikeCallsign(explicitCallsign) &&
            looksLikeCallsign(derivedCallsign) &&
            !mappedId.equals(CtDroneSpec.BuildMappedId(explicitCallsign, model, remoteId), true)
        val resolvedCallsign = if (legacyTeamOwnerInCallsign) derivedCallsign else explicitCallsign.ifEmpty {
            sequenceOf(legacy, derivedCallsign).firstOrNull(::looksLikeCallsign).orEmpty()
        }
        val resolvedName = sequenceOf(explicitName, legacy, explicitCallsign)
            .firstOrNull { it.isNotEmpty() && !looksLikeCallsign(it) }
            .orEmpty()

        return RidMappingOwnerFields(
            ownerName = resolvedName,
            ownerCallsign = resolvedCallsign
        )
    }

    private fun looksLikeCallsign(value: String): Boolean =
        callsignPattern.matches(value.trim())

    private fun String?.cleanUnlessPlaceholder(placeholders: Set<String>): String {
        val value = this?.trim().orEmpty()
        return value.takeUnless { it.lowercase(Locale.US) in placeholders }.orEmpty()
    }

    @JvmOverloads
    fun validateEntry(organization: String, entry: EditableRidMapping, others: List<EditableRidMapping>, requireOrganization: Boolean = true): List<String> {
        val errors = validate(organization, listOf(entry), requireOrganization).toMutableList()
        if (others.any { normalizeRemoteId(it.remoteId) == normalizeRemoteId(entry.remoteId) })
            errors += "Remote ID is already listed."
        if (others.any { it.ownerCallsign.trim().equals(entry.ownerCallsign.trim(), true) && it.model.trim().equals(entry.model.trim(), true) })
            errors += "Model must be unique for this owner callsign."
        return errors.map { it.removePrefix("Aircraft 1: ") }
    }

    @JvmOverloads
    fun validate(
        organization: String,
        mappings: List<EditableRidMapping>,
        requireOrganization: Boolean = true
    ): List<String> {
        val errors = mutableListOf<String>()
        if (requireOrganization && normalizeOrganization(organization).isEmpty()) {
            errors += "Organization is required."
        }
        val remoteIds = mutableSetOf<String>()
        val ownerModels = mutableSetOf<String>()
        mappings.forEachIndexed { index, raw ->
            val row = index + 1
            errors += raw.readiness.validationErrors().map { "Aircraft $row: $it" }
            val remoteId = normalizeRemoteId(raw.remoteId)
            val callsign = raw.ownerCallsign.trim()
            val model = raw.model.trim()
            if (!remoteIdPattern.matches(remoteId)) {
                errors += "Aircraft $row: Remote ID must contain only A-Z and 0-9."
            } else if (!remoteIds.add(remoteId)) {
                errors += "Aircraft $row: Remote ID is already listed."
            }
            if (callsign.isEmpty()) {
                errors += "Aircraft $row: Pilot callsign or name is required."
            }
            if (model.isEmpty()) {
                errors += "Aircraft $row: Model is required."
            } else {
                val ownerModelKey = "${callsign.lowercase(Locale.US)}\u0000${model.lowercase(Locale.US)}"
                if (!ownerModels.add(ownerModelKey)) {
                    errors += "Aircraft $row: Model must be unique for this owner callsign."
                }
            }
        }
        return errors
    }

    /**
     * Display order for the RID Map Entries list. Does not mutate [entries].
     * Blank owners (empty after trim) sort after every named owner. Within a
     * group, owner, Remote ID, then designator use a case-insensitive,
     * accent-sensitive collator. Equal keys keep input order.
     */
    fun <T> sortedForDisplay(
        entries: List<T>,
        locale: Locale = Locale.getDefault(),
        ownerName: (T) -> String,
        remoteId: (T) -> String,
        designator: (T) -> String,
    ): List<T> {
        if (entries.isEmpty()) return emptyList()
        val collator = (Collator.getInstance(locale).clone() as Collator).apply {
            strength = Collator.SECONDARY
        }
        return entries.withIndex().sortedWith { left, right ->
            val leftOwner = ownerName(left.value).trim()
            val rightOwner = ownerName(right.value).trim()
            val leftBlank = leftOwner.isEmpty()
            val rightBlank = rightOwner.isEmpty()
            if (leftBlank != rightBlank) return@sortedWith if (leftBlank) 1 else -1
            val byOwner = collator.compare(leftOwner, rightOwner)
            if (byOwner != 0) return@sortedWith byOwner
            val byRemoteId = collator.compare(remoteId(left.value), remoteId(right.value))
            if (byRemoteId != 0) return@sortedWith byRemoteId
            val byDesignator = collator.compare(designator(left.value), designator(right.value))
            if (byDesignator != 0) return@sortedWith byDesignator
            left.index.compareTo(right.index)
        }.map { it.value }
    }
}
