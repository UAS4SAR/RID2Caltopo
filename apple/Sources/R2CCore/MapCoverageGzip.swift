import Foundation
import zlib

/// Standard RFC 1952 gzip for coverage grid files (readable by `gunzip` and Java `GZIPInputStream`).
enum MapCoverageGzip {
    static func isGzip(_ data: Data) -> Bool {
        data.count >= 2 && data[data.startIndex] == 0x1f && data[data.startIndex + 1] == 0x8b
    }

    static func compress(_ input: Data) throws -> Data {
        var stream = z_stream()
        let initStatus = deflateInit2_(&stream, Z_DEFAULT_COMPRESSION, Z_DEFLATED, 15 + 16, 8, Z_DEFAULT_STRATEGY,
                                       ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size))
        guard initStatus == Z_OK else { throw MapCoverageGzipError.failed }
        defer { deflateEnd(&stream) }
        var output = Data()
        let chunk = 64 * 1024
        var buffer = [UInt8](repeating: 0, count: chunk)
        try input.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            stream.next_in = UnsafeMutablePointer<Bytef>(mutating: raw.bindMemory(to: Bytef.self).baseAddress)
            stream.avail_in = uInt(input.count)
            repeat {
                let status: Int32 = buffer.withUnsafeMutableBufferPointer { buf in
                    stream.next_out = buf.baseAddress
                    stream.avail_out = uInt(chunk)
                    return deflate(&stream, Z_FINISH)
                }
                let produced = chunk - Int(stream.avail_out)
                output.append(buffer, count: produced)
                if status == Z_STREAM_END { break }
                guard status == Z_OK || status == Z_BUF_ERROR else { throw MapCoverageGzipError.failed }
                if produced == 0 && status == Z_BUF_ERROR { throw MapCoverageGzipError.failed }
            } while true
        }
        return output
    }

    static func decompress(_ input: Data) throws -> Data {
        guard !input.isEmpty else { return Data() }
        var stream = z_stream()
        let initStatus = inflateInit2_(&stream, 15 + 32, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size))
        guard initStatus == Z_OK else { throw MapCoverageGzipError.failed }
        defer { inflateEnd(&stream) }
        var output = Data()
        let chunk = 64 * 1024
        var buffer = [UInt8](repeating: 0, count: chunk)
        try input.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            stream.next_in = UnsafeMutablePointer<Bytef>(mutating: raw.bindMemory(to: Bytef.self).baseAddress)
            stream.avail_in = uInt(input.count)
            while true {
                let status: Int32 = buffer.withUnsafeMutableBufferPointer { buf in
                    stream.next_out = buf.baseAddress
                    stream.avail_out = uInt(chunk)
                    return inflate(&stream, Z_NO_FLUSH)
                }
                let produced = chunk - Int(stream.avail_out)
                output.append(buffer, count: produced)
                if status == Z_STREAM_END { break }
                guard status == Z_OK else { throw MapCoverageGzipError.failed }
                if produced == 0 && stream.avail_in == 0 { break }
            }
        }
        return output
    }

    /// Reads a grid file that may be plain JSON or gzip.
    static func readJSON(_ url: URL) throws -> Data {
        let data = try Data(contentsOf: url)
        return isGzip(data) ? try decompress(data) : data
    }
}

enum MapCoverageGzipError: Error { case failed }
