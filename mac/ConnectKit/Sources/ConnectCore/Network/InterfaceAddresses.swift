import Darwin
import Foundation

/// The IPv4 addresses put in the pairing code, so the phone can try them before Bonjour.
public enum InterfaceAddresses {
    public struct Interface: Sendable, Equatable {
        public var name: String
        public var address: String
        public var isUp: Bool
        public var isRunning: Bool
        public var isLoopback: Bool

        public init(name: String, address: String, isUp: Bool = true, isRunning: Bool = true, isLoopback: Bool = false) {
            self.name = name; self.address = address; self.isUp = isUp; self.isRunning = isRunning; self.isLoopback = isLoopback
        }
    }

    /// Up and running, Ethernet and Wi-Fi (`en*`) first; no loopback, link-local, VPN tunnel or AirDrop
    /// interfaces; each address once.
    public static func filter(_ interfaces: [Interface]) -> [String] {
        let usable = interfaces.filter { interface in
            interface.isUp && interface.isRunning && !interface.isLoopback
                && !interface.address.hasPrefix("169.254.") && !interface.address.hasPrefix("127.")
                && !interface.name.hasPrefix("utun") && !interface.name.hasPrefix("awdl") && !interface.name.hasPrefix("llw")
        }
        let sorted = usable.enumerated().sorted { a, b in
            let ka = (a.element.name.hasPrefix("en") ? 0 : 1, a.element.name, a.offset)
            let kb = (b.element.name.hasPrefix("en") ? 0 : 1, b.element.name, b.offset)
            return ka < kb
        }
        var seen = Set<String>()
        return sorted.map(\.element.address).filter { seen.insert($0).inserted }
    }

    /// This Mac's IPv4 interfaces, from `getifaddrs`.
    public static func currentInterfaces() -> [Interface] {
        var result: [Interface] = []
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return [] }
        defer { freeifaddrs(head) }
        for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let entry = pointer.pointee
            guard let addr = entry.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let address = String(decoding: host.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
            let flags = Int32(entry.ifa_flags)
            result.append(Interface(name: String(cString: entry.ifa_name), address: address,
                                    isUp: flags & IFF_UP != 0, isRunning: flags & IFF_RUNNING != 0,
                                    isLoopback: flags & IFF_LOOPBACK != 0))
        }
        return result
    }

    public static func current() -> [String] { filter(currentInterfaces()) }
}
