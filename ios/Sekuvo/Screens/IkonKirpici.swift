import SekuvoCore
import SwiftUI

/// Kendi ikonu için kırpıcı (Android `IkonKirpici`): resim sürüklenir, iki
/// parmakla ya da düğmelerle yakınlaştırılır; çerçeve listedeki rozetin
/// yuvarlak köşeli karesidir.
///
/// Durum ve hesap `IkonKirpma`'da (çekirdekte sınanıyor), burada yalnız çizim
/// ve hareketler. Gelen resim ham piksellerdir (`HamResim`): burada hiçbir
/// dosya biçimi çözülmez. Çıktı 128×128 PNG, `onTamam`'a alan metni olarak gider.
struct IkonKirpici: View {
    let resim: HamResim
    let onIptal: () -> Void
    let onTamam: (String) -> Void
    /// Aynı pikseller, çizim için (dosya biçimi yok).
    private let goruntu: CGImage?

    init(resim: HamResim, onIptal: @escaping () -> Void, onTamam: @escaping (String) -> Void) {
        self.resim = resim
        self.onIptal = onIptal
        self.onTamam = onTamam
        goruntu = resim.goruntu
    }

    @Environment(VaultModel.self) private var kasa
    @State private var yakinlik = 1.0
    @State private var merkez = CGPoint.zero
    /// Süren hareketin başındaki durum; iki parmak değdiyse o hareket artık
    /// yalnız yakınlaştırır (ilk parmağın kayması merkezi oynatmasın).
    @State private var hareket: (merkez: CGPoint, yakinlik: Double, iki: Bool, oran: Double, odak: CGPoint)?
    @State private var isleniyor = false

    /// Çerçevenin kenar boşluğu (Android: 24 dp her yandan).
    private let pay = 48.0

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                GeometryReader { g in
                    let f = max(1, min(g.size.width, g.size.height) - pay)
                    // Durum burada okunur: çizim kapanışı gövdenin dışında
                    // çalıştığı için okuduğunu SwiftUI izlemez, değişince yeniden çizilmezdi.
                    let (m, y) = (merkez, yakinlik)
                    Canvas { ctx, boyut in ciz(&ctx, boyut, f, merkez: m, yakinlik: y) }
                        .contentShape(Rectangle())
                        .gesture(hareketler(f: f, boyut: g.size))
                        .accessibilityHidden(true)
                }
                .background(Color.black)
                .clipped()
                Text(L("icon_crop_hint"))
                    .font(.footnote).foregroundStyle(Theme.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16).padding(.top, 12)
                HStack(spacing: 4) {
                    Button { yakinlastir(1 / IkonKirpma.adim) } label: {
                        Image(systemName: "minus.magnifyingglass").font(.title3).frame(width: 44, height: 44)
                    }
                    .disabled(yakinlik <= IkonKirpma.enAzYakinlik(resim))
                    .accessibilityLabel(L("icon_crop_zoom_out"))
                    Button { yakinlastir(IkonKirpma.adim) } label: {
                        Image(systemName: "plus.magnifyingglass").font(.title3).frame(width: 44, height: 44)
                    }
                    .disabled(yakinlik >= IkonKirpma.enCokYakinlik)
                    .accessibilityLabel(L("icon_crop_zoom_in"))
                    Spacer()
                    Button(L("settings_cancel"), action: onIptal).buttonStyle(.bordered)
                    Button(L("icon_crop_use"), action: kullan).buttonStyle(.borderedProminent).disabled(isleniyor)
                        .padding(.leading, 8)
                }
                .padding(.leading, 8).padding(.trailing, 16).padding(.vertical, 12)
            }
            // Zemin açıkça boyanır: yoksa tam ekran sayfanın altındaki sayfa
            // tuval dışındaki yerlerden görünebilir.
            .background(Theme.background)
            .navigationTitle(L("icon_crop_title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(action: onIptal) { Image(systemName: "xmark") }
                        .accessibilityLabel(L("settings_cancel"))
                }
            }
        }
    }

    /// Ortada çerçeve; çerçevenin dışı karartılır. Saydam kalan yer listede
    /// rozetin zemininde görünür, burada da öyle.
    private func ciz(_ ctx: inout GraphicsContext, _ boyut: CGSize, _ f: Double, merkez: CGPoint, yakinlik: Double) {
        let w = Double(resim.genislik), h = Double(resim.yukseklik)
        let s = f / min(w, h) * yakinlik
        let cerceve = CGRect(x: boyut.width / 2 - f / 2, y: boyut.height / 2 - f / 2, width: f, height: f)
        let delik = Path(roundedRect: cerceve, cornerRadius: f / 3)
        ctx.fill(delik, with: .color(Theme.surfaceContainerHighest))
        if let goruntu {
            let cx = boyut.width / 2 + merkez.x * f, cy = boyut.height / 2 + merkez.y * f
            ctx.draw(Image(decorative: goruntu, scale: 1),
                     in: CGRect(x: cx - w * s / 2, y: cy - h * s / 2, width: w * s, height: h * s))
        }
        var perde = Path(CGRect(origin: .zero, size: boyut))
        perde.addPath(delik)
        ctx.fill(perde, with: .color(.black.opacity(0.62)), style: FillStyle(eoFill: true))
        ctx.stroke(delik, with: .color(.white.opacity(0.9)), lineWidth: 2)
    }

    /// Tek parmak kaydırır; iki parmak, ilk değdikleri nokta yerinde kalacak
    /// biçimde yakınlaştırır.
    private func hareketler(f: Double, boyut: CGSize) -> some Gesture {
        SimultaneousGesture(DragGesture(minimumDistance: 1), MagnifyGesture())
            .onChanged { d in
                var h = hareket ?? (merkez, yakinlik, false, 1, .zero)
                if let m = d.second {
                    h.iki = true
                    h.oran = m.magnification
                    h.odak = CGPoint(x: (m.startLocation.x - boyut.width / 2) / f,
                                     y: (m.startLocation.y - boyut.height / 2) / f)
                }
                hareket = h
                let kayma = h.iki ? .zero : d.first.map {
                    CGPoint(x: $0.translation.width / f, y: $0.translation.height / f)
                } ?? .zero
                (merkez, yakinlik) = IkonKirpma.donustur(merkez: h.merkez, yakinlik: h.yakinlik, oran: h.oran,
                                                        odak: h.odak, kayma: kayma, resim)
            }
            .onEnded { _ in hareket = nil }
    }

    /// Düğmeler: tek parmakla ya da erişilebilirlik araçlarıyla da
    /// yakınlaştırılabilsin. Çerçevenin ortası yerinde kalır.
    private func yakinlastir(_ oran: Double) {
        (merkez, yakinlik) = IkonKirpma.donustur(merkez: merkez, yakinlik: yakinlik, oran: oran, resim)
    }

    private func kullan() {
        isleniyor = true
        let (r, y, m) = (resim, yakinlik, merkez)
        Task {
            let metin = await Task.detached(priority: .userInitiated) {
                IkonKirpma.ikonMetni(r, yakinlik: y, merkez: m)
            }.value
            isleniyor = false
            if let metin { onTamam(metin) } else { kasa.show(L("icon_error_open")) }
        }
    }
}
