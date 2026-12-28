import SwiftUI
import UIKit
import CoreImage
import AVFoundation
import AudioToolbox

// MARK: - Image loader (session cookie-aware + NSCache + disk cache)

final class ImageLoader {
    static let shared = ImageLoader()
    private let cache = NSCache<NSString, UIImage>()
    private var inflight: [String: Task<UIImage?, Never>] = [:]
    private let lock = NSLock()
    private let dir: URL

    private init() {
        cache.countLimit = 400
        dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("posters", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    private func fileURL(for key: String) -> URL {
        let name = String(format: "%08llx", key.hashValueBits)
        return dir.appendingPathComponent(name)
    }

    private func diskData(_ key: String) -> Data? {
        try? Data(contentsOf: fileURL(for: key))
    }

    private func saveDisk(_ data: Data, key: String) {
        try? data.write(to: fileURL(for: key), options: .atomic)
    }

    func load(_ rawPath: String) async -> UIImage? {
        let full = APIClient.shared.resolve(rawPath)
        guard !full.isEmpty, let url = URL(string: full) else { return nil }
        let key = full

        lock.lock()
        if let img = cache.object(forKey: key as NSString) {
            lock.unlock()
            return img
        }
        if let existing = inflight[key] {
            lock.unlock()
            return await existing.value
        }
        lock.unlock()

        let task = Task<UIImage?, Never> {
            if let cached = self.diskData(key), let img = UIImage(data: cached) {
                self.lock.lock(); self.cache.setObject(img, forKey: key as NSString); self.lock.unlock()
                return img
            }
            var req = URLRequest(url: url, timeoutInterval: 30)
            req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
            let cookie = APIClient.shared.cookieHeader()
            if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
            guard let (data, resp) = try? await APIClient.shared.session.data(for: req),
                  (resp as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? false,
                  let img = UIImage(data: data) else {
                return nil
            }
            self.saveDisk(data, key: key)
            self.lock.lock(); self.cache.setObject(img, forKey: key as NSString); self.lock.unlock()
            return img
        }

        lock.lock()
        inflight[key] = task
        lock.unlock()

        let result = await task.value
        lock.lock()
        inflight.removeValue(forKey: key)
        lock.unlock()
        return result
    }

    func clearMemory() {
        cache.removeAllObjects()
    }
}

private extension String {
    var hashValueBits: UInt64 {
        var h: UInt64 = 14695981039346656037
        for b in utf8 { h = (h ^ UInt64(b)) &* 1099511628211 }
        return h
    }
}

struct CachedImageView: View {
    let path: String?
    var contentMode: ContentMode = .fill
    var showPlaceholder: Bool = true

    @State private var image: UIImage?
    @State private var loadedKey: String = ""

    var body: some View {
        GeometryReader { geo in
            ZStack {
                if let img = image {
                    Image(uiImage: img)
                        .resizable()
                        .aspectRatio(contentMode: contentMode)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                } else if showPlaceholder {
                    Rectangle()
                        .fill(Color.gray.opacity(0.18))
                        .overlay(
                            Image(systemName: "film")
                                .font(.system(size: 22))
                                .foregroundColor(.secondary.opacity(0.5))
                        )
                }
            }
        }
        .task(id: path ?? "") {
            let key = path ?? ""
            guard !key.isEmpty else { image = nil; loadedKey = ""; return }
            if loadedKey == key && image != nil { return }
            let loaded = await ImageLoader.shared.load(key)
            if !Task.isCancelled && (path ?? "") == key {
                withAnimation(.easeInOut(duration: 0.2)) { self.image = loaded }
                self.loadedKey = key
            }
        }
    }
}

// MARK: - Small UI building blocks

struct BadgeView: View {
    let text: String
    var fg: Color = .white
    var bg: Color = Color.black.opacity(0.6)

    var body: some View {
        Text(text)
            .font(.system(size: 10, weight: .semibold))
            .lineLimit(1)
            .padding(.horizontal, 5)
            .padding(.vertical, 2)
            .background(bg)
            .clipShape(RoundedRectangle(cornerRadius: 5))
    }
}

struct ChipView: View {
    let label: String
    let selected: Bool
    let theme: ThemeColors
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(label)
                .font(.system(size: 12.5, weight: selected ? .semibold : .regular))
                .lineLimit(1)
                .padding(.horizontal, 11)
                .padding(.vertical, 6)
                .background(selected ? theme.accent.opacity(0.2) : theme.panel2.opacity(theme.glass ? 0.6 : 1))
                .foregroundColor(selected ? theme.accent : theme.text)
                .clipShape(Capsule())
                .overlay(Capsule().stroke(selected ? theme.accent.opacity(0.65) : theme.border, lineWidth: 1))
        }
        .buttonStyle(.plain)
    }
}

struct EmptyStateView: View {
    let theme: ThemeColors
    var icon: String = "film"
    var title: String
    var message: String = ""
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 40))
                .foregroundColor(theme.muted)
            Text(title)
                .font(.system(size: 16, weight: .semibold))
                .foregroundColor(theme.text)
            if !message.isEmpty {
                Text(message)
                    .font(.system(size: 13))
                    .foregroundColor(theme.muted)
                    .multilineTextAlignment(.center)
            }
            if let actionTitle, let action {
                Button(action: action) {
                    Text(actionTitle)
                        .font(.system(size: 14, weight: .semibold))
                        .padding(.horizontal, 20)
                        .padding(.vertical, 9)
                        .background(theme.accent)
                        .foregroundColor(.black)
                        .clipShape(Capsule())
                }
            }
        }
        .padding(24)
        .frame(maxWidth: .infinity)
    }
}

struct PosterCard: View {
    let item: UnifiedItem
    let theme: ThemeColors

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            GeometryReader { geo in
                ZStack(alignment: .topLeading) {
                    CachedImageView(path: item.poster, contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            if item.vote > 0 {
                                BadgeView(text: String(format: "%.1f", item.vote), fg: .black, bg: Color(red: 0.96, green: 0.72, blue: 0.25))
                            }
                            Spacer(minLength: 0)
                            BadgeView(text: item.source == "douban" ? "豆瓣" : "TMDB", fg: .white, bg: item.source == "douban" ? Color.orange.opacity(0.75) : Color.blue.opacity(0.65))
                        }
                        Spacer(minLength: 0)
                        HStack {
                            if item.inLibrary {
                                BadgeView(text: "已入库", fg: Color(hex: "#5EE0B8"), bg: Color.black.opacity(0.72))
                            }
                            Spacer(minLength: 0)
                        }
                    }
                    .padding(5)
                }
            }
            .aspectRatio(2/3, contentMode: .fit)
            .background(Color.gray.opacity(0.18))
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(theme.border, lineWidth: 0.8))

            Text(item.title.isEmpty ? "未命名" : item.title)
                .font(.system(size: 12.5, weight: .medium))
                .lineLimit(1)
                .foregroundColor(item.inLibrary ? theme.accent : theme.text)

            HStack(spacing: 4) {
                Text(yearText)
                    .font(.system(size: 11))
                    .foregroundColor(theme.muted)
                Text("·")
                    .font(.system(size: 11))
                    .foregroundColor(theme.muted)
                Text(item.mediaType == "tv" ? "剧集" : "电影")
                    .font(.system(size: 11))
                    .foregroundColor(theme.muted)
            }
        }
        .contentShape(Rectangle())
    }

    private var yearText: String {
        if let y = item.year, !y.isEmpty { return y }
        if let d = item.date, d.count >= 4 { return String(d.prefix(4)) }
        return "—"
    }
}

// MARK: - Grid column helper (adapts to rotation / iPad width / Split View)

func adaptiveGridColumns(width: CGFloat, minItemWidth: CGFloat, maxColumns: Int = 10) -> [GridItem] {
    let w = max(1, width - 24)
    let count = min(maxColumns, max(2, Int(w / minItemWidth)))
    return Array(repeating: GridItem(.flexible(), spacing: 10), count: count)
}

// MARK: - QR Code rendering (CoreImage)

enum QRCodeRenderer {
    static func image(from string: String, size: CGFloat = 300) -> UIImage? {
        let filter = CIFilter(name: "CIQRCodeGenerator")
        filter?.setValue(Data(string.utf8), forKey: "inputMessage")
        filter?.setValue("M", forKey: "inputCorrectionLevel")
        guard let ci = filter?.outputImage else { return nil }
        let scale = size / ci.extent.width
        let scaled = ci.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let ctx = CIContext(options: nil)
        guard let cg = ctx.createCGImage(scaled, from: scaled.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

struct QRCodeView: View {
    let payload: String
    var size: CGFloat = 220

    var body: some View {
        Group {
            if let img = QRCodeRenderer.image(from: payload, size: size) {
                Image(uiImage: img)
                    .interpolation(.none)
                    .resizable()
                    .aspectRatio(contentMode: .fit)
            } else {
                Rectangle().fill(Color.gray.opacity(0.2))
            }
        }
        .frame(width: size, height: size)
        .padding(14)
        .background(Color.white)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }
}

// MARK: - QR Scanner (AVFoundation metadata output)

struct QRScannerView: UIViewControllerRepresentable {
    let onScan: (String) -> Void
    var onClose: (() -> Void)? = nil

    func makeUIViewController(context: Context) -> QRScannerController {
        let vc = QRScannerController()
        vc.onScan = onScan
        vc.onClose = onClose
        return vc
    }

    func updateUIViewController(_ uiViewController: QRScannerController, context: Context) {}
}

final class QRScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onScan: ((String) -> Void)?
    var onClose: (() -> Void)?
    private let session = AVCaptureSession()
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var lastCode = ""
    private var lastTime: Date = .distantPast
    private let statusLabel = UILabel()
    private let scanBox = UIView()
    private let torchButton = UIButton(type: .system)
    private var torchOn = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        setupUI()
        checkPermissionAndStart()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
        let side = min(view.bounds.width, view.bounds.height) * 0.68
        scanBox.frame = CGRect(x: (view.bounds.width - side) / 2, y: (view.bounds.height - side) / 2 - 30, width: side, height: side)
        statusLabel.frame = CGRect(x: 24, y: scanBox.frame.maxY + 22, width: view.bounds.width - 48, height: 44)
        torchButton.frame = CGRect(x: (view.bounds.width - 140) / 2, y: statusLabel.frame.maxY + 12, width: 140, height: 40)
    }

    private func setupUI() {
        let closeBtn = UIButton(type: .system)
        closeBtn.setTitle("关闭", for: .normal)
        closeBtn.setTitleColor(.white, for: .normal)
        closeBtn.titleLabel?.font = .boldSystemFont(ofSize: 16)
        closeBtn.backgroundColor = UIColor.black.withAlphaComponent(0.45)
        closeBtn.layer.cornerRadius = 18
        closeBtn.frame = CGRect(x: view.bounds.width - 84, y: 56, width: 68, height: 36)
        closeBtn.autoresizingMask = [.flexibleLeftMargin]
        closeBtn.addTarget(self, action: #selector(closeTapped), for: .touchUpInside)
        view.addSubview(closeBtn)

        scanBox.layer.borderColor = UIColor(red: 0, green: 0.78, blue: 0.63, alpha: 1).cgColor
        scanBox.layer.borderWidth = 2.5
        scanBox.layer.cornerRadius = 14
        scanBox.backgroundColor = .clear
        view.addSubview(scanBox)

        statusLabel.textColor = .white
        statusLabel.font = .systemFont(ofSize: 14)
        statusLabel.textAlignment = .center
        statusLabel.numberOfLines = 2
        statusLabel.text = "将 TV 端显示的登录二维码放入框内\n格式：metastream://tv-login?t=…"
        view.addSubview(statusLabel)

        torchButton.setTitle("手电筒", for: .normal)
        torchButton.setTitleColor(.white, for: .normal)
        torchButton.backgroundColor = UIColor.white.withAlphaComponent(0.2)
        torchButton.layer.cornerRadius = 20
        torchButton.addTarget(self, action: #selector(toggleTorch), for: .touchUpInside)
        view.addSubview(torchButton)
    }

    private func checkPermissionAndStart() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: startSession()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { [weak self] ok in
                DispatchQueue.main.async {
                    if ok { self?.startSession() } else { self?.statusLabel.text = "未获得相机权限，请在系统设置中开启相机权限" }
                }
            }
        default:
            statusLabel.text = "未获得相机权限，请在系统设置中开启相机权限"
        }
    }

    private func startSession() {
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            guard let self else { return }
            guard let device = AVCaptureDevice.default(for: .video) else {
                DispatchQueue.main.async { self.statusLabel.text = "当前设备没有可用摄像头" }
                return
            }
            do {
                let input = try AVCaptureDeviceInput(device: device)
                guard self.session.canAddInput(input) else { return }
                self.session.addInput(input)
                let output = AVCaptureMetadataOutput()
                guard self.session.canAddOutput(output) else { return }
                self.session.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: DispatchQueue.main)
                output.metadataObjectTypes = [.qr]

                DispatchQueue.main.async {
                    let layer = AVCaptureVideoPreviewLayer(session: self.session)
                    layer.videoGravity = .resizeAspectFill
                    layer.frame = self.view.bounds
                    self.view.layer.insertSublayer(layer, at: 0)
                    self.previewLayer = layer
                    self.session.startRunning()
                }
            } catch {
                DispatchQueue.main.async { self.statusLabel.text = "无法启动相机：\(error.localizedDescription)" }
            }
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            if self?.session.isRunning == true { self?.session.stopRunning() }
        }
    }

    @objc private func closeTapped() {
        onClose?()
    }

    @objc private func toggleTorch() {
        guard let device = AVCaptureDevice.default(for: .video), device.hasTorch else { return }
        do {
            try device.lockForConfiguration()
            torchOn.toggle()
            device.torchMode = torchOn ? .on : .off
            device.unlockForConfiguration()
        } catch {}
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard let obj = metadataObjects.first as? AVMetadataMachineReadableCodeObject, obj.type == .qr, let str = obj.stringValue else { return }
        let now = Date()
        if str == lastCode && now.timeIntervalSince(lastTime) < 2.0 { return }
        lastCode = str
        lastTime = now
        AudioServicesPlaySystemSound(1057)
        onScan?(str)
    }
}

// MARK: - Share / AirPlay helpers

enum ShareHelper {
    static func present(_ items: [Any]) {
        let act = UIActivityViewController(activityItems: items, applicationActivities: nil)
        guard let scene = UIApplication.shared.connectedScenes.first(where: { $0.activationState == .foregroundActive }) as? UIWindowScene
            ?? UIApplication.shared.connectedScenes.first as? UIWindowScene,
              let root = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController ?? scene.windows.first?.rootViewController else {
            return
        }
        var presenter = root
        while let p = presenter.presentedViewController { presenter = p }
        if let pop = act.popoverPresentationController {
            pop.sourceView = presenter.view
            pop.sourceRect = CGRect(x: presenter.view.bounds.midX, y: presenter.view.bounds.midY, width: 1, height: 1)
            pop.permittedArrowDirections = []
        }
        presenter.present(act, animated: true)
    }

    static func openURL(_ urlString: String) {
        guard let url = URL(string: urlString) else { return }
        UIApplication.shared.open(url, options: [:], completionHandler: nil)
    }

    static func openExternalPlayer(urlString: String, app: String) {
        let enc = urlString.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? urlString
        switch app {
        case "infuse": openURL("infuse://x-callback-url/play?url=" + enc)
        case "vlc": openURL("vlc://" + urlString)
        case "nplayer": openURL("nplayer-" + urlString)
        default: openURL(urlString)
        }
    }
}

struct AirPlayButton: UIViewRepresentable {
    let tint: UIColor

    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.tintColor = tint
        v.activeTintColor = tint
        v.prioritizesVideoDevices = true
        return v
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
