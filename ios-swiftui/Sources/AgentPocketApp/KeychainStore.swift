import Foundation
import Security

/// Minimal iOS Keychain wrapper storing the Gateway App Key securely outside UserDefaults.
final class KeychainStore {
    static let shared = KeychainStore()

    private let service = "com.lumi.agentpocket.ios.gateway"
    private let appKeyAccount = "gateway_app_key"

    private init() {}

    func readAppKey() -> String {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: appKeyAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess,
              let data = item as? Data,
              let value = String(data: data, encoding: .utf8)
        else {
            return ""
        }
        return value
    }

    @discardableResult
    func saveAppKey(_ value: String) -> Bool {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return deleteAppKey()
        }
        guard let encoded = trimmed.data(using: .utf8) else { return false }

        let baseQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: appKeyAccount,
        ]
        let updateAttributes: [String: Any] = [
            kSecValueData as String: encoded,
        ]
        let updateStatus = SecItemUpdate(baseQuery as CFDictionary, updateAttributes as CFDictionary)
        if updateStatus == errSecSuccess {
            return true
        }
        if updateStatus == errSecItemNotFound {
            var addQuery = baseQuery
            addQuery[kSecValueData as String] = encoded
            addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(addQuery as CFDictionary, nil) == errSecSuccess
        }
        return false
    }

    @discardableResult
    func deleteAppKey() -> Bool {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: appKeyAccount,
        ]
        let status = SecItemDelete(query as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }
}

/// Persists non-secret gateway host configuration in UserDefaults and pairs it with KeychainStore.
struct GatewayConnectionConfig: Equatable {
    static let defaultOrigin = "http://10.0.0.100:8899"
    private static let originDefaultsKey = "agentpocket.gateway.origin"

    var gatewayOrigin: String
    var appKey: String

    var normalizedOrigin: String {
        var trimmed = gatewayOrigin.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        return trimmed
    }

    var isValid: Bool {
        guard let url = URL(string: normalizedOrigin),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty
        else {
            return false
        }
        return !appKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    static func load(defaults: UserDefaults = .standard, keychain: KeychainStore = .shared) -> GatewayConnectionConfig {
        let origin = defaults.string(forKey: originDefaultsKey) ?? defaultOrigin
        let key = keychain.readAppKey()
        return GatewayConnectionConfig(gatewayOrigin: origin, appKey: key)
    }

    func save(defaults: UserDefaults = .standard, keychain: KeychainStore = .shared) {
        defaults.set(normalizedOrigin, forKey: Self.originDefaultsKey)
        keychain.saveAppKey(appKey)
    }
}
