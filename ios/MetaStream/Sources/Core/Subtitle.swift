import Foundation
import CoreFoundation

struct SubCue {
    let s: Double
    let e: Double
    let text: String
}

enum SubtitleParser {
    static func decodeBase64(_ b64: String?) -> Data {
        guard let b64 else { return Data() }
        var s = b64.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("data:"), let comma = s.firstIndex(of: ",") {
            s = String(s[s.index(after: comma)...])
        }
        return Data(base64Encoded: s, options: .ignoreUnknownCharacters) ?? Data()
    }

    static func decodeBytes(_ data: Data) -> String {
        if data.count >= 2 {
            let b0 = data[data.startIndex], b1 = data[data.startIndex + 1]
            if b0 == 0xFF && b1 == 0xFE { return String(data: data.dropFirst(2), encoding: .utf16LittleEndian) ?? "" }
            if b0 == 0xFE && b1 == 0xFF { return String(data: data.dropFirst(2), encoding: .utf16BigEndian) ?? "" }
        }
        if let s = String(data: data, encoding: .utf8) { return s }
        // GB18030 via CoreFoundation
        let cfEnc = CFStringEncoding(CFStringEncodings.GB_18030_2000.rawValue)
        let nsEnc = CFStringConvertEncodingToNSStringEncoding(cfEnc)
        let gb = String.Encoding(rawValue: nsEnc)
        if let s = String(data: data, encoding: gb) { return s }
        if let s = String(data: data, encoding: .isoLatin1) { return s }
        return String(decoding: data, as: UTF8.self)
    }

    private static func toSec(_ str: String) -> Double {
        let t = str.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")
        let parts = t.components(separatedBy: ":")
        guard parts.count >= 2, let secF = Double(parts[parts.count - 1]), let minF = Double(parts[parts.count - 2]) else { return 0 }
        let hours = parts.count >= 3 ? (Double(parts[parts.count - 3]) ?? 0) : 0
        return hours * 3600 + minF * 60 + secF
    }

    private static func stripAssTags(_ t: String) -> String {
        var s = t.replacingOccurrences(of: "\\{[^}]*\\}", with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: "\\N", with: "\n")
            .replacingOccurrences(of: "\\n", with: "\n")
            .replacingOccurrences(of: "\\h", with: " ")
        s = s.replacingOccurrences(of: "[ \\t]+\\n", with: "\n", options: .regularExpression)
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func cleanPlainText(_ t: String) -> String {
        var s = t
        // Remove common HTML tags except line breaks
        s = s.replacingOccurrences(of: "<br\\s*/?>", with: "\n", options: .regularExpression)
        s = s.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&nbsp;", with: " ")
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func parseCues(_ rawIn: String?, name: String?) -> [SubCue] {
        guard let rawIn else { return [] }
        var raw = rawIn.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        if raw.hasPrefix("\u{FEFF}") { raw.removeFirst() }
        let lowerName = (name ?? "").lowercased()
        let ext = lowerName.contains(".") ? String(lowerName.split(separator: ".").last ?? "") : ""
        var out: [SubCue] = []

        let isAss = ext == "ass" || ext == "ssa" || (raw.range(of: "\\[Events\\]", options: [.regularExpression, .caseInsensitive]) != nil && raw.contains("Dialogue:"))

        if isAss {
            var inEvents = false
            var cStart = 1, cEnd = 2, cText = 9
            for line in raw.components(separatedBy: "\n") {
                let t = line.trimmingCharacters(in: .whitespaces)
                if t.hasPrefix("[") { inEvents = t.lowercased() == "[events]"; continue }
                if !inEvents { continue }
                if t.lowercased().hasPrefix("format") && t.contains(":") {
                    let cols = t[t.index(after: t.firstIndex(of: ":")!)...].components(separatedBy: ",")
                    for (i, col) in cols.enumerated() {
                        let c = col.trimmingCharacters(in: .whitespaces).lowercased()
                        if c == "start" { cStart = i } else if c == "end" { cEnd = i } else if c == "text" { cText = i }
                    }
                    continue
                }
                guard t.lowercased().hasPrefix("dialogue"), let colon = t.firstIndex(of: ":") else { continue }
                let body = String(t[t.index(after: colon)...])
                var parts = body.components(separatedBy: ",")
                let maxIdx = max(cStart, max(cEnd, cText))
                while parts.count <= maxIdx { parts.append("") }
                if cText < parts.count - 1 {
                    let tail = parts[cText...].joined(separator: ",")
                    parts = Array(parts.prefix(cText)) + [tail]
                }
                let s = toSec(parts[safe: cStart] ?? "")
                let e = toSec(parts[safe: cEnd] ?? "")
                let text = stripAssTags(parts[safe: cText] ?? "")
                if e > s && !text.isEmpty { out.append(SubCue(s: s, e: e, text: text)) }
            }
        } else {
            if raw.lowercased().hasPrefix("webvtt") {
                if let nl = raw.firstIndex(of: "\n") { raw = String(raw[raw.index(after: nl)...]) }
            }
            let blocks = raw.components(separatedBy: "\n\n").filter { $0.contains("-->") || $0.contains("\n\n-->") }
            // Split by blank lines robustly (handles \n\n and multiple blank lines)
            let normalized = raw.replacingOccurrences(of: "\n\\s*\n", with: "\n\n", options: .regularExpression)
            let realBlocks = normalized.components(separatedBy: "\n\n")
            _ = blocks
            for b in realBlocks {
                let lines = b.components(separatedBy: "\n")
                guard let li = lines.firstIndex(where: { $0.contains("-->") }) else { continue }
                let line = lines[li]
                let parts = line.components(separatedBy: "-->")
                guard parts.count >= 2 else { continue }
                let s = toSec(parts[0])
                let e = toSec(parts[1].trimmingCharacters(in: .whitespaces).components(separatedBy: " ").first ?? parts[1])
                let text = lines[(li + 1)...].joined(separator: "\n")
                let cleaned = cleanPlainText(text)
                if e > s && !cleaned.isEmpty { out.append(SubCue(s: s, e: e, text: cleaned)) }
            }
        }
        return out.sorted { $0.s < $1.s }
    }

    static func activeText(cues: [SubCue], t: Double) -> String? {
        for c in cues {
            if t >= c.s && t <= c.e { return c.text }
            if c.s > t { break }
        }
        return nil
    }
}

private extension Array {
    subscript(safe index: Int) -> Element? {
        indices.contains(index) ? self[index] : nil
    }
}

final class SubtitleController {
    static let modeOff = ""
    static let modeFile = "file"
    static let modeEmbedded = "embedded"

    let itemId: String
    private let storeKey: String
    private let defaults = UserDefaults.standard
    private let onChange: () -> Void

    var mode: String = SubtitleController.modeOff
    var cues: [SubCue] = []
    var rawText: String = ""
    var fileName: String = ""
    var label: String = ""
    var offset: Double = 0
    var embeddedIndex: Int = 0

    init(itemId: String, onChange: @escaping () -> Void) {
        self.itemId = itemId
        self.storeKey = "ms_sub_\(itemId)"
        self.onChange = onChange
    }

    var stateLabel: String {
        if mode == SubtitleController.modeFile { return label.isEmpty ? "已开启" : label }
        if mode == SubtitleController.modeEmbedded { return "内嵌字幕" }
        return "关闭"
    }

    var useEmbeddedTrack: Bool { mode == SubtitleController.modeEmbedded }
    var active: Bool { mode != SubtitleController.modeOff }

    private func fileURL() -> URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("subs", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var h: UInt64 = 14695981039346656037
        for b in itemId.utf8 { h = (h ^ UInt64(b)) &* 1099511628211 }
        let safeHash = String(format: "%016llx", h)
        return dir.appendingPathComponent("sub_\(safeHash).txt")
    }

    private struct Saved: Codable {
        var mode: String
        var name: String
        var label: String
        var offset: Double
        var file: String
    }

    private func save() {
        if mode == SubtitleController.modeFile && !rawText.isEmpty {
            let raw = String(rawText.prefix(900_000))
            try? raw.data(using: .utf8)?.write(to: fileURL(), options: .atomic)
            let s = Saved(mode: mode, name: fileName, label: label, offset: offset, file: fileURL().lastPathComponent)
            if let d = try? JSONEncoder().encode(s) { defaults.set(d, forKey: storeKey) }
        } else {
            let s = Saved(mode: mode.isEmpty ? "off" : mode, name: "", label: "", offset: offset, file: "")
            if let d = try? JSONEncoder().encode(s) { defaults.set(d, forKey: storeKey) }
        }
    }

    @discardableResult
    func restore() -> Bool {
        guard let data = defaults.data(forKey: storeKey), let s = try? JSONDecoder().decode(Saved.self, from: data) else { return false }
        offset = s.offset
        if s.mode == "file" && !s.file.isEmpty {
            let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("subs", isDirectory: true)
            let url = dir.appendingPathComponent(s.file)
            if let rawData = try? Data(contentsOf: url) {
                let raw = String(data: rawData, encoding: .utf8) ?? ""
                let list = SubtitleParser.parseCues(raw, name: s.name)
                if !list.isEmpty {
                    cues = list; rawText = raw; fileName = s.name
                    label = s.label.isEmpty ? (fileName.isEmpty ? "字幕" : fileName) : s.label
                    mode = SubtitleController.modeFile
                    onChange()
                    return true
                }
            }
        }
        if s.mode == "off" { mode = SubtitleController.modeOff; onChange() }
        return false
    }

    func applyRaw(bytes: Data, name: String, labelText: String) throws {
        let raw = SubtitleParser.decodeBytes(bytes)
        try applyRawText(raw, name: name, labelText: labelText)
    }

    func applyBase64(_ b64: String, name: String, labelText: String) throws {
        try applyRaw(bytes: SubtitleParser.decodeBase64(b64), name: name, labelText: labelText)
    }

    func applyRawText(_ raw: String, name: String, labelText: String) throws {
        let list = SubtitleParser.parseCues(raw, name: name)
        guard !list.isEmpty else {
            throw ApiError(message: "未能解析字幕内容，请确认文件是 SRT / ASS / SSA / VTT 文本字幕", code: 422)
        }
        cues = list
        rawText = raw
        fileName = name.isEmpty ? "subtitle.srt" : name
        label = labelText.isEmpty ? fileName : labelText
        offset = 0
        mode = SubtitleController.modeFile
        save()
        onChange()
    }

    func useEmbedded(_ idx: Int) {
        mode = SubtitleController.modeEmbedded
        embeddedIndex = max(0, idx)
        save()
        onChange()
    }

    func setOffset(_ v: Double) {
        offset = (v * 10).rounded() / 10.0
        save()
        onChange()
    }

    func addOffset(_ delta: Double) {
        setOffset(delta == 0 ? 0 : offset + delta)
    }

    func disable() {
        mode = SubtitleController.modeOff
        save()
        onChange()
    }

    var offsetText: String { String(format: offset >= 0 ? "+%.1fs" : "%.1fs", offset) }

    func textAt(_ time: Double) -> String? {
        guard mode == SubtitleController.modeFile, !cues.isEmpty else { return nil }
        let t = time + offset
        var lo = 0, hi = cues.count - 1, ans = -1
        while lo <= hi {
            let mid = (lo + hi) >> 1
            if cues[mid].s <= t { ans = mid; lo = mid + 1 } else { hi = mid - 1 }
        }
        if ans < 0 { return nil }
        var i = ans
        let floor = max(0, ans - 4)
        while i >= floor {
            let c = cues[i]
            if t >= c.s && t <= c.e { return c.text }
            i -= 1
        }
        return nil
    }
}
