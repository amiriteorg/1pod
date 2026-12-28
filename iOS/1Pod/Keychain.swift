import Foundation
import Security

/// One value kept in the keychain, on this device only, and in no backup that leaves it.
struct KeychainItem<Value: Codable> {
    /// What it is kept under, such as "app.1pod.player.feeds".
    let service: String

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: "account"]
    }

    func save(_ value: Value) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        SecItemDelete(query as CFDictionary)
        var item = query
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(item as CFDictionary, nil)
    }

    func load() -> Value? {
        var find = query
        find[kSecReturnData as String] = true
        find[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(find as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(Value.self, from: data)
    }

    func delete() {
        SecItemDelete(query as CFDictionary)
    }
}

/// For requests that carry a name and password. A redirect to another host is followed without
/// them: they are for the one the listener gave them to.
final class LoginStaysHome: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(Self.redirected(task, to: request))
    }

    static func redirected(_ task: URLSessionTask, to request: URLRequest) -> URLRequest? {
        guard let original = task.originalRequest, let login = original.value(forHTTPHeaderField: "Authorization") else { return request }
        // Never on to plain HTTP with something private under way.
        guard request.url?.scheme?.lowercased() == "https" else { return nil }
        var next = request
        next.setValue(request.url?.host == original.url?.host ? login : nil, forHTTPHeaderField: "Authorization")
        return next
    }
}
