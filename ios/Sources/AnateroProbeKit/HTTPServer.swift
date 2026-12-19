import Foundation
#if canImport(Darwin)
import Darwin
#endif

/// One HTTP call to probe: `GET /dumpUiTree`, `POST /tap` with a JSON body.
public struct HTTPRequest {
    public let method: String
    public let path: String
    public let body: Data
    /// The headers, by lowercased name; the first of each name.
    public let headers: [String: String]

    public init(method: String, path: String, body: Data, headers: [String: String] = [:]) {
        self.method = method
        self.path = path
        self.body = body
        self.headers = headers
    }

    /// The header called [name], in any case, or nil.
    public func header(_ name: String) -> String? { headers[name.lowercased()] }

    /// The body as a JSON object; empty when there is none.
    public var json: [String: Any] { JSON.object(body) }
}

/// What probe answers: JSON, or a PNG for a screenshot. Errors are `{"error": …}` with a 4xx, or 501.
public struct HTTPResponse {
    public var status: Int
    public var contentType: String
    public var body: Data

    public init(status: Int, contentType: String, body: Data) {
        self.status = status
        self.contentType = contentType
        self.body = body
    }

    public static func json(_ value: Any?, status: Int = 200) -> HTTPResponse {
        HTTPResponse(status: status, contentType: "application/json; charset=utf-8", body: JSON.data(value))
    }

    public static func error(_ message: String, status: Int = 404) -> HTTPResponse {
        json(["error": message], status: status)
    }

    public static func png(_ data: Data) -> HTTPResponse {
        HTTPResponse(status: 200, contentType: "image/png", body: data)
    }

    public static let ok = json(["ok": true])
}

public enum HTTPServerError: Error, CustomStringConvertible {
    case socket(String)
    case portTaken(UInt16)

    public var description: String {
        switch self {
        case .socket(let why): return "probe: no socket: \(why)"
        case .portTaken(let port): return "probe: port \(port) is taken"
        }
    }
}

/// A small HTTP/1.1 server on 127.0.0.1 only: one request per connection (it answers `Connection: close`), bodies by
/// `Content-Length`. Each connection gets its own thread, so a long call (a wait) never blocks a short one; callers
/// that need one call at a time serialize in their handler. It hands the handler only the calls [ProbeAccess] lets
/// through, with [token], and refuses the others with 403.
public final class HTTPServer {
    public let port: UInt16
    private let token: String?
    private let fd: Int32
    private let handler: (HTTPRequest) -> HTTPResponse
    private let lock = NSLock()
    private var running = true

    /// Binds 127.0.0.1:[port] (0 picks a free one, see [port]) and starts answering with [handler] the calls that
    /// bring [token]. With no token it refuses every call.
    public init(port: UInt16, token: String?, handler: @escaping (HTTPRequest) -> HTTPResponse) throws {
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { throw HTTPServerError.socket(String(cString: strerror(errno))) }
        var yes: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_addr.s_addr = inet_addr("127.0.0.1")
        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
        }
        guard bound == 0, listen(fd, 32) == 0 else {
            close(fd)
            throw HTTPServerError.portTaken(port)
        }
        var actual = sockaddr_in()
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        _ = withUnsafeMutablePointer(to: &actual) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { getsockname(fd, $0, &length) }
        }
        self.fd = fd
        self.port = UInt16(bigEndian: actual.sin_port)
        self.token = token
        self.handler = handler
        let thread = Thread { [weak self] in self?.acceptLoop() }
        thread.name = "probe-http"
        thread.start()
    }

    deinit { stop() }

    /// Stops listening. Calls in progress finish.
    public func stop() {
        lock.lock()
        defer { lock.unlock() }
        guard running else { return }
        running = false
        shutdown(fd, SHUT_RDWR)
        close(fd)
    }

    private var isRunning: Bool {
        lock.lock()
        defer { lock.unlock() }
        return running
    }

    private func acceptLoop() {
        while isRunning {
            let client = accept(fd, nil, nil)
            if client < 0 {
                if !isRunning { return }
                continue
            }
            var yes: Int32 = 1
            setsockopt(client, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size))
            let handler = self.handler
            let port = self.port, token = self.token
            let thread = Thread { HTTPServer.serve(client, port: port, token: token, handler) }
            thread.name = "probe-call"
            thread.start()
        }
    }

    private static func serve(_ client: Int32, port: UInt16, token: String?, _ handler: (HTTPRequest) -> HTTPResponse) {
        defer { close(client) }
        let response: HTTPResponse
        if let request = read(client) {
            response = answer(request, port: port, token: token, handler)
        } else {
            response = .error("Not an HTTP request", status: 400)
        }
        write(client, response)
    }

    /// [handler]'s answer to [request], or 403 when [ProbeAccess] refuses it.
    static func answer(_ request: HTTPRequest, port: UInt16, token: String?, _ handler: (HTTPRequest) -> HTTPResponse) -> HTTPResponse {
        let refusal = ProbeAccess.refusal(
            port: port, host: request.header("Host"), origin: request.header("Origin"),
            token: request.header(ProbeAccess.tokenHeader), expected: token
        )
        if let refusal { return .error(refusal, status: ProbeAccess.refusedStatus) }
        return handler(request)
    }

    /// Reads one request: the request line, the headers, and `Content-Length` bytes of body.
    static func read(_ client: Int32) -> HTTPRequest? {
        var buffer = Data()
        var chunk = [UInt8](repeating: 0, count: 64 * 1024)
        let separator = Data("\r\n\r\n".utf8)
        var headerEnd: Range<Data.Index>?
        while headerEnd == nil {
            let n = recv(client, &chunk, chunk.count, 0)
            if n <= 0 { return nil }
            buffer.append(chunk, count: n)
            headerEnd = buffer.range(of: separator)
            if buffer.count > 1 << 20 && headerEnd == nil { return nil }
        }
        guard let end = headerEnd, let head = String(data: buffer[buffer.startIndex..<end.lowerBound], encoding: .utf8) else { return nil }
        return parse(head: head, rest: buffer[end.upperBound...]) { needed in
            var more = Data()
            while more.count < needed {
                let n = recv(client, &chunk, min(chunk.count, needed - more.count), 0)
                if n <= 0 { break }
                more.append(chunk, count: n)
            }
            return more
        }
    }

    /// The largest body a call may send: a screenshot is the largest answer, and no call sends anything near it.
    static let maxBody = 16 << 20

    /// Parses the head of a request; [readMore] reads the body bytes not in [rest] yet.
    static func parse(head: String, rest: Data, readMore: (Int) -> Data) -> HTTPRequest? {
        let lines = head.components(separatedBy: "\r\n")
        let parts = lines.first?.split(separator: " ") ?? []
        guard parts.count >= 2 else { return nil }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            let pair = line.split(separator: ":", maxSplits: 1)
            if pair.count == 2 {
                let name = pair[0].trimmingCharacters(in: .whitespaces).lowercased()
                if headers[name] == nil { headers[name] = pair[1].trimmingCharacters(in: .whitespaces) }
            }
        }
        let length = headers["content-length"].flatMap { Int($0) } ?? 0
        guard (0...maxBody).contains(length) else { return nil }
        var body = Data(rest)
        if body.count < length { body.append(readMore(length - body.count)) }
        if body.count > length { body = body.prefix(length) }
        let target = String(parts[1])
        let path = target.split(separator: "?", maxSplits: 1).first.map(String.init) ?? target
        return HTTPRequest(method: String(parts[0]), path: path, body: body, headers: headers)
    }

    private static func write(_ client: Int32, _ response: HTTPResponse) {
        let head = "HTTP/1.1 \(response.status) \(reason(response.status))\r\n" +
            "Content-Type: \(response.contentType)\r\n" +
            "Content-Length: \(response.body.count)\r\n" +
            "Connection: close\r\n\r\n"
        var data = Data(head.utf8)
        data.append(response.body)
        data.withUnsafeBytes { raw in
            var sent = 0
            while sent < raw.count {
                let n = send(client, raw.baseAddress! + sent, raw.count - sent, 0)
                if n <= 0 { return }
                sent += n
            }
        }
    }

    private static func reason(_ status: Int) -> String {
        switch status {
        case 200: return "OK"
        case 400: return "Bad Request"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 405: return "Method Not Allowed"
        case 501: return "Not Implemented"
        default: return status < 400 ? "OK" : "Error"
        }
    }
}

/// Calls another probe server on 127.0.0.1, synchronously: the runner uses it to reach the app's own server.
public enum HTTPClient {
    public struct Answer {
        public let status: Int
        public let contentType: String
        public let body: Data
    }

    /// Calls [path] on 127.0.0.1:[port] with [token], or returns nil when nothing answers there.
    public static func call(port: UInt16, token: String?, method: String, path: String, body: Data, timeout: TimeInterval = 90) -> Answer? {
        guard let url = URL(string: "http://127.0.0.1:\(port)\(path)") else { return nil }
        var request = URLRequest(url: url, timeoutInterval: timeout)
        request.httpMethod = method
        if let token { request.setValue(token, forHTTPHeaderField: ProbeAccess.tokenHeader) }
        if method != "GET" {
            request.httpBody = body
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let done = DispatchSemaphore(value: 0)
        var answer: Answer?
        let task = URLSession.shared.dataTask(with: request) { data, response, _ in
            if let http = response as? HTTPURLResponse {
                answer = Answer(status: http.statusCode, contentType: http.value(forHTTPHeaderField: "Content-Type") ?? "", body: data ?? Data())
            }
            done.signal()
        }
        task.resume()
        done.wait()
        return answer
    }
}
