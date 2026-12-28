import Foundation

enum Fmt {
    static let userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1 MetaStream/0.4.8"

    static func fmtTime(_ seconds: Double) -> String {
        let s = max(0, Int64(seconds.rounded(.down)))
        let h = s / 3600, m = (s % 3600) / 60, ss = s % 60
        if h > 0 { return String(format: "%lld:%02lld:%02lld", h, m, ss) }
        return String(format: "%02lld:%02lld", m, ss)
    }

    static func fmtSize(_ bytes: Int64) -> String {
        if bytes <= 0 { return "0 B" }
        var b = Double(bytes)
        let units = ["B", "KB", "MB", "GB", "TB"]
        var i = 0
        while b >= 1024 && i < units.count - 1 { b /= 1024; i += 1 }
        if i == 0 || b >= 100 { return String(format: "%.0f %@", b, units[i]) }
        return String(format: "%.1f %@", b, units[i])
    }

    static func fmtBitrate(_ bps: Int64) -> String {
        if bps <= 0 { return "—" }
        if bps >= 100_000_000 { return String(format: "%.0f Mbps", Double(bps) / 1_000_000) }
        if bps >= 1_000_000 { return String(format: "%.2f Mbps", Double(bps) / 1_000_000) }
        if bps >= 1_000 { return String(format: "%.0f kbps", Double(bps) / 1_000) }
        return "\(bps) bps"
    }

    static func fmtFps(_ fps: Double) -> String {
        if fps <= 0 { return "—" }
        if abs(fps - fps.rounded()) < 0.01 { return "\(Int(fps.rounded())) fps" }
        var s = String(format: "%.2f", fps)
        while s.hasSuffix("0") { s.removeLast() }
        if s.hasSuffix(".") { s.removeLast() }
        return s + " fps"
    }

    private static let isoFull: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    private static let isoBasic: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func parseDate(_ raw: String?) -> Date? {
        guard let raw, !raw.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        let s = raw.trimmingCharacters(in: .whitespaces)
        if let d = isoFull.date(from: s) ?? isoBasic.date(from: s) { return d }
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        for p in ["yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd"] {
            df.dateFormat = p
            if let d = df.date(from: s) { return d }
        }
        return nil
    }

    static func fmtDate(_ raw: String?) -> String {
        guard let d = parseDate(raw) else { return raw ?? "" }
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "yyyy-MM-dd"
        return df.string(from: d)
    }

    static func fmtDateTime(_ raw: String?) -> String {
        guard let d = parseDate(raw) else { return raw ?? "" }
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "yyyy-MM-dd HH:mm"
        return df.string(from: d)
    }

    static func expireText(_ u: UserView?) -> String {
        guard let u else { return "—" }
        if u.neverExpires { return "永不过期（管理员）" }
        guard let exp = u.expireAt, !exp.trimmingCharacters(in: .whitespaces).isEmpty else { return "—" }
        return fmtDate(exp) + (u.expired ? "（已过期）" : "")
    }

    static func expireText115(_ acc: Account115?) -> String {
        guard let acc else { return "未知" }
        if acc.forever { return "永久有效" }
        if acc.expire > 0 {
            let ms = acc.expire > 1_000_000_000_000 ? acc.expire : acc.expire * 1000
            let df = DateFormatter()
            df.dateFormat = "yyyy-MM-dd"
            return df.string(from: Date(timeIntervalSince1970: Double(ms) / 1000))
        }
        return "未知（接口未返回）"
    }

    static func roleLabel(_ role: String) -> String {
        switch role {
        case "admin": return "管理员"
        case "member": return "成员"
        case "guest": return "访客"
        default: return role
        }
    }

    static func qualityLabel(_ q: String?) -> String {
        switch q ?? "" {
        case "original": return "原画"
        case "1080": return "1080P"
        case "720": return "720P"
        case "480": return "480P"
        default: return q ?? ""
        }
    }

    static func playModeLabel(_ m: String) -> String { m == "relay" ? "NAS 转发" : "302 直连" }

    static func encoderLabel(_ enc: String?) -> String {
        switch enc ?? "" {
        case "nvenc": return "NVIDIA NVENC"
        case "qsv": return "Intel QSV"
        case "amf": return "AMD AMF"
        case "videotoolbox": return "Apple VideoToolbox"
        case "software": return "软件编码 x264"
        default: return enc ?? ""
        }
    }

    static func normTitle(_ s: String?) -> String {
        guard let s else { return "" }
        var out = ""
        for ch in s.lowercased().unicodeScalars {
            let v = ch.value
            if (v >= 97 && v <= 122) || (v >= 48 && v <= 57) || (v >= 0x4e00 && v <= 0x9fa5) {
                out.unicodeScalars.append(ch)
            }
        }
        return out
    }

    static func genreLabel(_ key: String) -> String {
        let map = [
            "action": "动作", "adventure": "冒险", "animation": "动画", "comedy": "喜剧", "crime": "犯罪",
            "documentary": "纪录片", "drama": "剧情", "family": "家庭", "fantasy": "奇幻", "history": "历史",
            "horror": "恐怖", "music": "音乐", "mystery": "悬疑", "romance": "爱情", "scifi": "科幻",
            "thriller": "惊悚", "war": "战争", "western": "西部", "short": "短片"
        ]
        return map[key] ?? key
    }

    static func audioLabel(_ a: StreamInfo?, _ i: Int) -> String {
        guard let a else { return "音轨 \(i + 1)" }
        let lang = (a.language ?? "").trimmingCharacters(in: .whitespaces)
        let title = (a.title ?? "").trimmingCharacters(in: .whitespaces)
        if !lang.isEmpty || !title.isEmpty {
            let l = lang.isEmpty ? title : (title.isEmpty ? lang : lang + " · " + title)
            return "\(l) #\(i + 1)"
        }
        let codec = (a.codecName?.isEmpty == false ? a.codecName!.uppercased() : "音轨")
        return "\(codec)\(a.channels > 0 ? " \(a.channels)声道" : "") #\(i + 1)"
    }

    static func probeVideoDesc(_ p: ProbeInfo?) -> String {
        guard let p, let v = p.video else { return "—" }
        var parts: [String] = []
        if v.width > 0 && v.height > 0 { parts.append("\(v.width)×\(v.height)") }
        if let c = v.codecName, !c.isEmpty { parts.append(c.uppercased()) }
        if let h = v.hdrType, !h.isEmpty { parts.append(h) }
        if v.bitDepth > 8 { parts.append("\(v.bitDepth)bit") }
        if let f = p.format, !f.isEmpty { parts.append(f) }
        return parts.isEmpty ? "—" : parts.joined(separator: " · ")
    }

    static func probeAudioDesc(_ p: ProbeInfo?) -> String {
        guard let p, let auds = p.audios, !auds.isEmpty else { return "—" }
        return auds.map { a in
            var s = ""
            if let l = a.language, !l.isEmpty { s += l + " " }
            if let c = a.codecName, !c.isEmpty { s += c.uppercased() } else { s += "未知编码" }
            if a.channels > 0 { s += " \(a.channels)声道" }
            return s
        }.joined(separator: " / ")
    }

    static func joinNonEmpty(_ sep: String, _ items: [String]?) -> String {
        (items ?? []).filter { !$0.isEmpty }.joined(separator: sep)
    }

    static func nonEmpty(_ s: String?, _ def: String = "") -> String {
        guard let s, !s.isEmpty else { return def }
        return s
    }
}
