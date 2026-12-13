import Foundation

/// Bluetooth SIG assigned numbers bundled in `sig_tables.txt` (public assigned
/// numbers, copy dated 2026-12-05). Loaded once. Lookups are in memory.
public enum BtrxSigTables {
    public struct Sizes: Equatable, Sendable {
        public var companies: Int
        public var services: Int
        public var members: Int
        public var bytes: Int
    }

    private struct Tables {
        var companies: [Int: String] = [:]
        var services: [Int: String] = [:]
        var members: [Int: String] = [:]
        var bytes: Int = 0
    }

    /// Lock-owned cache. The static is an immutable reference; mutable tables stay inside the lock.
    private final class Store: @unchecked Sendable {
        private let lock = NSLock()
        private var tables: Tables?

        func loaded() -> Bool {
            lock.lock(); defer { lock.unlock() }
            return tables != nil
        }

        func company(_ id: Int) -> String? {
            lock.lock(); defer { lock.unlock() }
            return tables?.companies[id]
        }

        func service(_ id: Int) -> String? {
            lock.lock(); defer { lock.unlock() }
            return tables?.services[id]
        }

        func member(_ id: Int) -> String? {
            lock.lock(); defer { lock.unlock() }
            return tables?.members[id]
        }

        func sizes() -> Sizes? {
            lock.lock(); defer { lock.unlock() }
            guard let tables else { return nil }
            return Sizes(companies: tables.companies.count, services: tables.services.count,
                         members: tables.members.count, bytes: tables.bytes)
        }

        func replace(_ built: Tables) {
            lock.lock(); defer { lock.unlock() }
            tables = built
        }
    }

    private static let store = Store()

    public static func install(_ text: String) {
        _ = parse(text)
    }

    public static func loaded() -> Bool {
        store.loaded()
    }

    /// SIG company name, with no short-name override. Nil when unknown or not loaded.
    public static func company(_ id: Int) -> String? {
        if id == 0 { return nil }
        return store.company(id & 0xFFFF)
    }

    public static func service(_ uuid: Int) -> String? {
        store.service(uuid & 0xFFFF)
    }

    public static func member(_ uuid: Int) -> String? {
        store.member(uuid & 0xFFFF)
    }

    public static func sizes() -> Sizes? {
        store.sizes()
    }

    /// Bundle resource. Safe to call more than once. Does not download.
    public static func loadBundled() {
        if loaded() { return }
        guard let url = Bundle.module.url(forResource: "sig_tables", withExtension: "txt"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return }
        install(text)
    }

    public static func parse(_ text: String) -> (companies: Int, services: Int, members: Int, bytes: Int) {
        var built = Tables()
        built.bytes = text.lengthOfBytes(using: .utf8)
        for line in text.split(separator: "\n", omittingEmptySubsequences: true) {
            if line.first == "#" { continue }
            let parts = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
            guard parts.count >= 3, let id = Int(parts[1], radix: 16) else { continue }
            let name = parts.dropFirst(2).joined(separator: "\t")
            switch parts[0] {
            case "C": if built.companies[id] == nil { built.companies[id] = name }
            case "S": if built.services[id] == nil { built.services[id] = name }
            case "M": if built.members[id] == nil { built.members[id] = name }
            default: break
            }
        }
        store.replace(built)
        return (built.companies.count, built.services.count, built.members.count, built.bytes)
    }
}
