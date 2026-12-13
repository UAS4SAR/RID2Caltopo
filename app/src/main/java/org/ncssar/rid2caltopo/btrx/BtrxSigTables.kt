package org.ncssar.rid2caltopo.btrx

/**
 * Bluetooth SIG assigned numbers bundled in `assets/btrx/sig_tables.txt`
 * (public assigned numbers, copy dated 2026-12-05). Loaded once. Lookups are
 * in-memory. Short names in [BtrxMakers] stay the display names when present.
 */
object BtrxSigTables {
    data class Sizes(val companies: Int, val services: Int, val members: Int, val bytes: Int)

    private class Tables(
        val companies: Map<Int, String>,
        val services: Map<Int, String>,
        val members: Map<Int, String>,
        val bytes: Int,
    )

    @Volatile private var tables: Tables? = null

    fun install(text: String) {
        tables = parse(text)
    }

    fun loaded(): Boolean = tables != null

    fun sizes(): Sizes? = tables?.let { Sizes(it.companies.size, it.services.size, it.members.size, it.bytes) }

    /** SIG company name, with no [BtrxMakers] short-name override. Null when unknown or not loaded. */
    fun company(id: Int): String? = if (id == 0) null else tables?.companies?.get(id and 0xFFFF)

    fun service(uuid: Int): String? = tables?.services?.get(uuid and 0xFFFF)

    fun member(uuid: Int): String? = tables?.members?.get(uuid and 0xFFFF)

    private fun parse(text: String): Tables {
        val companies = HashMap<Int, String>()
        val services = HashMap<Int, String>()
        val members = HashMap<Int, String>()
        for (line in text.split('\n')) {
            if (line.isEmpty() || line[0] == '#') continue
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val id = parts[1].toIntOrNull(16) ?: continue
            val name = parts.subList(2, parts.size).joinToString("\t")
            when (parts[0]) {
                "C" -> companies.putIfAbsent(id, name)
                "S" -> services.putIfAbsent(id, name)
                "M" -> members.putIfAbsent(id, name)
            }
        }
        return Tables(companies, services, members, text.toByteArray(Charsets.UTF_8).size)
    }
}
