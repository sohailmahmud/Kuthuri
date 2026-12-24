import AVKit
import Shared
import SwiftUI

/// Photos and videos of the place in sight, full screen, one after the other.
struct PhotoViewer: View {
    let messages: Observed<any Message>
    @State private var now: FileEntry
    @State private var isBare = false
    @StateObject private var listing = Observed<Listing>(kuthuri.explorer.listing)
    @StateObject private var state = Observed<ExplorerState>(kuthuri.explorer.state)
    @Environment(\.dismiss) private var dismiss

    private var explorer: AppleExplorer { kuthuri.explorer }

    init(first: FileEntry, messages: Observed<any Message>) {
        self.messages = messages
        _now = State(initialValue: first)
    }

    private var files: [FileEntry] {
        (listing.value?.files ?? []).filter {
            let category = FileCategory.companion.of(mimeType: $0.version.mimeType)
            return category == .image || category == .video
        }
    }

    var body: some View {
        // As it is now, for a favorite that was just marked.
        let file = files.first { $0.key == now.key } ?? now
        NavigationStack {
            Pages(files: files, now: $now) { withAnimation { isBare.toggle() } }
                .ignoresSafeArea()
                .background((isBare ? Color.black : Color(.systemBackground)).ignoresSafeArea())
                .safeAreaInset(edge: .bottom) { if !isBare && files.count > 1 { Strip(files: files, now: $now) } }
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { bars(file) }
                .toolbar(isBare ? .hidden : .visible, for: .navigationBar, .bottomBar)
        }
        .statusBarHidden(isBare)
        .messages(messages)
        .sheet(isPresented: Binding(get: { state.value?.detailsOf != nil }, set: { if !$0 { explorer.showFile(file: nil) } })) {
            DetailsView(messages: messages)
        }
        .onChange(of: files.map(\.key)) { keys in
            // Moved to the trash, or away.
            if !keys.contains(now.key) { dismiss() }
        }
        .onDisappear { explorer.stopLooking() }
    }

    @ToolbarContentBuilder private func bars(_ file: FileEntry) -> some ToolbarContent {
        ToolbarItem(placement: .navigationBarLeading) { Button("Close", systemImage: "chevron.backward") { dismiss() } }
        ToolbarItem(placement: .principal) {
            VStack(spacing: 0) {
                Text(file.shownOn.formatted(date: .long, time: .omitted)).font(.subheadline.weight(.semibold))
                Text(file.shownOn.formatted(date: .omitted, time: .shortened)).font(.caption).foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
        }
        ToolbarItemGroup(placement: .bottomBar) {
            Button("Share", systemImage: "square.and.arrow.up") { explorer.shareFile(file: file) }.disabled(!file.isAvailable)
            Spacer()
            Button(file.isFavorite ? "Remove favorite" : "Favorite", systemImage: file.isFavorite ? "star.fill" : "star") {
                explorer.setFavorite(file: file, favorite: !file.isFavorite)
            }
            Spacer()
            Button("Details", systemImage: "info.circle") { explorer.showFile(file: file) }
            Spacer()
            Button("Move to trash", systemImage: "trash") {
                // The one after it, or before it at the end.
                if let index = files.firstIndex(where: { $0.key == file.key }), files.count > 1 {
                    now = files[index + 1 < files.count ? index + 1 : index - 1]
                }
                explorer.trashFile(file: file)
            }
        }
    }
}

private struct Strip: View {
    let files: [FileEntry]
    @Binding var now: FileEntry

    var body: some View {
        ScrollViewReader { scroll in
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 2) {
                    ForEach(files) { file in
                        let isNow = file.key == now.key
                        Button { now = file } label: {
                            FilePreview(version: file.version)
                                .frame(width: isNow ? 44 : 30, height: 44)
                                .clipShape(RoundedRectangle(cornerRadius: 5))
                                .padding(.horizontal, isNow ? 5 : 0)
                        }
                        .buttonStyle(.plain)
                        .id(file.key)
                    }
                }
                .padding(.horizontal)
            }
            .frame(height: 52)
            .onAppear { scroll.scrollTo(now.key, anchor: .center) }
            .onChange(of: now.key) { key in withAnimation { scroll.scrollTo(key, anchor: .center) } }
        }
        // The same can be done by swiping.
        .accessibilityHidden(true)
    }
}

/// UIKit's pages load one by one. SwiftUI's would load thousands.
private struct Pages: UIViewControllerRepresentable {
    let files: [FileEntry]
    @Binding var now: FileEntry
    let onTap: () -> Void

    final class Coordinator: NSObject, UIPageViewControllerDataSource, UIPageViewControllerDelegate {
        var parent: Pages
        init(_ parent: Pages) { self.parent = parent }

        func page(_ file: FileEntry) -> UIViewController {
            let page = Single(rootView: PhotoPage(file: file) { [weak self] in self?.parent.onTap() })
            page.file = file
            page.view.backgroundColor = .clear
            return page
        }

        private func beside(_ controller: UIViewController, _ step: Int) -> UIViewController? {
            guard let file = (controller as? Single)?.file, let index = parent.files.firstIndex(where: { $0.key == file.key }) else { return nil }
            if index + step == parent.files.count { kuthuri.explorer.showMore() }
            return parent.files.indices.contains(index + step) ? page(parent.files[index + step]) : nil
        }

        func pageViewController(_ pages: UIPageViewController, viewControllerBefore controller: UIViewController) -> UIViewController? {
            beside(controller, -1)
        }

        func pageViewController(_ pages: UIPageViewController, viewControllerAfter controller: UIViewController) -> UIViewController? {
            beside(controller, 1)
        }

        func pageViewController(
            _ pages: UIPageViewController, didFinishAnimating finished: Bool, previousViewControllers: [UIViewController], transitionCompleted: Bool
        ) {
            if transitionCompleted, let file = (pages.viewControllers?.first as? Single)?.file { parent.now = file }
        }
    }

    final class Single: UIHostingController<PhotoPage> { var file: FileEntry? }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIPageViewController {
        let pages = UIPageViewController(transitionStyle: .scroll, navigationOrientation: .horizontal, options: [.interPageSpacing: 20])
        pages.dataSource = context.coordinator
        pages.delegate = context.coordinator
        pages.setViewControllers([context.coordinator.page(now)], direction: .forward, animated: false)
        return pages
    }

    func updateUIViewController(_ pages: UIPageViewController, context: Context) {
        let hadAll = context.coordinator.parent.files.map(\.key) == files.map(\.key)
        context.coordinator.parent = self
        let shown = (pages.viewControllers?.first as? Single)?.file
        if shown?.key != now.key {
            pages.setViewControllers([context.coordinator.page(now)], direction: .forward, animated: false)
        } else if !hadAll {
            // Makes it ask for the neighbours again.
            pages.dataSource = nil
            pages.dataSource = context.coordinator
        }
    }
}

struct PhotoPage: View {
    let file: FileEntry
    let onTap: () -> Void
    @State private var image: UIImage?
    @State private var player: AVPlayer?
    @State private var original: URL?
    @State private var isLoading = false
    @State private var isPlaying = false

    private var isVideo: Bool { FileCategory.companion.of(mimeType: file.version.mimeType) == .video }

    var body: some View {
        ZStack {
            if let player {
                VideoPlayer(player: player)
            } else if let image {
                Zoomable(image: image, onTap: onTap)
            } else {
                Image(systemName: isVideo ? "play.rectangle" : "photo").font(.largeTitle).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .contentShape(Rectangle())
                    .onTapGesture(perform: onTap)
            }
            if isLoading {
                ProgressView().padding(14).background(.regularMaterial, in: Circle())
            } else if isVideo && player == nil && file.isAvailable {
                Button("Play", systemImage: "play.fill") { isPlaying = true }
                    .labelStyle(.iconOnly).font(.title).foregroundStyle(Color.primary).padding(22).background(.regularMaterial, in: Circle())
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(file.name)
        .task(id: isPlaying) { await load() }
        .onDisappear(perform: close)
    }

    private func load() async {
        if image == nil, let small = try? await kuthuri.explorer.previewFile(version: file.version) { image = UIImage(contentsOfFile: small) }
        guard file.isAvailable, original == nil, !isVideo || isPlaying else { return }
        // Not for those that only pass by.
        if !isVideo { try? await Task.sleep(for: .milliseconds(300)) }
        guard !Task.isCancelled else { return }
        isLoading = true
        defer { isLoading = false }
        guard let whole = try? await kuthuri.explorer.originalFile(version: file.version) else { return }
        guard !Task.isCancelled else { return remove(whole) }
        original = whole
        if isVideo {
            let new = AVPlayer(url: whole)
            player = new
            new.play()
        } else if let large = await Task.detached(operation: { readAtScreenSize(whole) }).value, !Task.isCancelled {
            image = large
        }
    }

    private func close() {
        player?.pause()
        player = nil
        isPlaying = false
        if let original { remove(original) }
        original = nil
    }

    /// Each is in a directory of its own.
    private func remove(_ file: URL) { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
}

/// Large enough to zoom in, but never a 100-megapixel photo as a whole.
private func readAtScreenSize(_ file: URL) -> UIImage? {
    let options: [CFString: Any] = [
        kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
        kCGImageSourceShouldCacheImmediately: true, kCGImageSourceThumbnailMaxPixelSize: 4_096,
    ]
    guard let source = CGImageSourceCreateWithURL(file as CFURL, nil) else { return nil }
    return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
}

private struct Zoomable: UIViewRepresentable {
    let image: UIImage
    let onTap: () -> Void

    func makeUIView(context: Context) -> ZoomView { ZoomView() }

    func updateUIView(_ view: ZoomView, context: Context) {
        view.onTap = onTap
        view.show(image)
    }
}

private final class ZoomView: UIScrollView, UIScrollViewDelegate {
    var onTap: () -> Void = {}
    private let picture = UIImageView()
    private var laidOutFor = CGSize.zero

    init() {
        super.init(frame: .zero)
        delegate = self
        maximumZoomScale = 5
        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        contentInsetAdjustmentBehavior = .never
        addSubview(picture)
        let twice = UITapGestureRecognizer(target: self, action: #selector(tappedTwice))
        twice.numberOfTapsRequired = 2
        let once = UITapGestureRecognizer(target: self, action: #selector(tappedOnce))
        once.require(toFail: twice)
        addGestureRecognizer(twice)
        addGestureRecognizer(once)
    }

    required init?(coder: NSCoder) { fatalError("Not used") }

    func show(_ image: UIImage) {
        guard picture.image !== image else { return }
        // The original replaces its preview without a jump if it has the same shape.
        picture.image = image
        if zoomScale == 1 { laidOutFor = .zero }
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if laidOutFor != bounds.size, let size = picture.image?.size, size.width > 0, size.height > 0, bounds.width > 0 {
            laidOutFor = bounds.size
            zoomScale = 1
            let scale = min(bounds.width / size.width, bounds.height / size.height)
            picture.frame = CGRect(x: 0, y: 0, width: size.width * scale, height: size.height * scale)
            contentSize = picture.frame.size
        }
        center()
    }

    private func center() {
        contentInset = UIEdgeInsets(
            top: max(0, (bounds.height - picture.frame.height) / 2), left: max(0, (bounds.width - picture.frame.width) / 2), bottom: 0, right: 0
        )
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { picture }

    func scrollViewDidZoom(_ scrollView: UIScrollView) { center() }

    @objc private func tappedOnce() { onTap() }

    @objc private func tappedTwice(_ tap: UITapGestureRecognizer) {
        if zoomScale > 1 { return setZoomScale(1, animated: true) }
        let point = tap.location(in: picture)
        let size = CGSize(width: bounds.width / 2.5, height: bounds.height / 2.5)
        zoom(to: CGRect(origin: CGPoint(x: point.x - size.width / 2, y: point.y - size.height / 2), size: size), animated: true)
    }
}
