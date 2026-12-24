import CoreGraphics
import Foundation

/// Kullanıcının seçtiği resmin ham pikselleri (Android `ResimCozucu.HamResim`).
///
/// Dosyayı uygulamanın yardımcı uzantısı çözer: ayrı bir süreç, Apple'ın
/// sıkı kum havuzu (iOS 26+, "Enhanced Security" uzantısı). Kasa açıkken
/// veri anahtarı ana süreçtedir; resim çözücüler (JPEG, PNG, HEIF…) yerel
/// koddur ve özel hazırlanmış dosyalarla tetiklenen açıkları olmuştur. Ana
/// süreç bu yüzden hiçbir resim biçimi çözmez: elindeki yalnız bu dizidir ve
/// burada boyutu denetlenir.
///
/// Biçim: satır satır RGBA, kanal başına 8 bit, sRGB, alfa önceden çarpılmış
/// (Core Graphics'in çizdiği biçim), satır boyu `genislik * 4`.
public struct HamResim: Sendable, Equatable {

    /// Uzantının döndürdüğü en uzun kenar: kırpma için bol, belleğe hafif.
    public static let maxKenar = 1024

    /// Uzantıya gönderilen en büyük dosya: telefon fotoğraflarının çok üstü.
    public static let maxGiris = 40 * 1024 * 1024

    public let genislik: Int
    public let yukseklik: Int
    public let rgba: [UInt8]

    /// Uzantıdan gelen değerler; boyut tutmazsa nil. Önceden çarpılmış alfada
    /// renk alfayı geçemez, geçen kanal alfaya indirilir: bozuk ya da ele
    /// geçirilmiş bir uzantı tutarsız değer yollasa da çizim tanımlı kalır.
    public init?(genislik: Int, yukseklik: Int, rgba: [UInt8]) {
        guard (1...Self.maxKenar).contains(genislik), (1...Self.maxKenar).contains(yukseklik),
              rgba.count == genislik * yukseklik * 4 else { return nil }
        var duzgun = rgba
        duzgun.withUnsafeMutableBufferPointer { p in
            for i in stride(from: 0, to: p.count, by: 4) {
                let a = p[i + 3]
                if p[i] > a { p[i] = a }
                if p[i + 1] > a { p[i + 1] = a }
                if p[i + 2] > a { p[i + 2] = a }
            }
        }
        self.genislik = genislik
        self.yukseklik = yukseklik
        self.rgba = duzgun
    }

    /// Ekranda çizmek için aynı pikseller; dosya biçimi yok, çözücü çalışmaz.
    public var goruntu: CGImage? {
        guard let saglayici = CGDataProvider(data: Data(rgba) as CFData),
              let renk = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        return CGImage(width: genislik, height: yukseklik, bitsPerComponent: 8, bitsPerPixel: 32,
                       bytesPerRow: genislik * 4, space: renk,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                       provider: saglayici, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }
}

/// Kendi ikonu için kırpma (Android `IkonKirpici`): durum ekrana göre değil
/// çerçeveye göre tutulur. `yakinlik` 1 iken resmin kısa kenarı çerçeveyi tam
/// doldurur (en küçük değerde resim çerçeveye bütünüyle sığar, boşluk saydam
/// kalır); `merkez` resmin ortasının çerçeve ortasından kayması, çerçeve
/// kenarı cinsinden (x sağa, y aşağı).
public enum IkonKirpma {

    /// Yakınlaştırmanın üst sınırı: çerçeve kısa kenarın sekizde birini görür.
    public static let enCokYakinlik = 8.0

    /// Yakınlaştırma düğmelerinin bir basıştaki oranı.
    public static let adim = 1.25

    /// En küçük yakınlık: resmin tamamı çerçeveye sığar.
    public static func enAzYakinlik(_ r: HamResim) -> Double {
        Double(min(r.genislik, r.yukseklik)) / Double(max(r.genislik, r.yukseklik))
    }

    /// Resim çerçeveyi dolduruyorsa çerçeve resmin içinde, sığıyorsa resim
    /// çerçevenin içinde kalır.
    public static func sinirla(_ m: CGPoint, yakinlik: Double, _ r: HamResim) -> CGPoint {
        let w = Double(r.genislik), h = Double(r.yukseklik), k = min(w, h)
        let lx = abs(w / k * yakinlik - 1) / 2
        let ly = abs(h / k * yakinlik - 1) / 2
        return CGPoint(x: min(max(m.x, -lx), lx), y: min(max(m.y, -ly), ly))
    }

    /// Yakınlık `oran` kadar değişir, `odak` (çerçeve ortasına göre, çerçeve
    /// kenarı cinsinden) yerinde kalır; sonra resim `kayma` kadar kayar.
    /// Düğmeler odak ve kayma olmadan çağırır: çerçevenin ortası yerinde kalır.
    public static func donustur(merkez: CGPoint, yakinlik: Double, oran: Double = 1,
                                odak: CGPoint = .zero, kayma: CGPoint = .zero,
                                _ r: HamResim) -> (merkez: CGPoint, yakinlik: Double) {
        let yeni = min(max(yakinlik * oran, enAzYakinlik(r)), enCokYakinlik)
        let z = yeni / yakinlik
        let m = CGPoint(x: odak.x - (odak.x - merkez.x) * z + kayma.x,
                        y: odak.y - (odak.y - merkez.y) * z + kayma.y)
        return (sinirla(m, yakinlik: yeni, r), yeni)
    }

    /// Çerçevenin gördüğü kare → `kenar` kenarlı RGBA, alfa çarpılmamış
    /// (`IkonBicimi.yaz`'a hazır). Resmin dışında kalan yer saydamdır.
    public static func kirp(_ r: HamResim, yakinlik: Double, merkez: CGPoint,
                            kenar: Int = IkonBicimi.yazmaKenari) -> [UInt8]? {
        guard let kaynak = r.goruntu, let renk = CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(data: nil, width: kenar, height: kenar, bitsPerComponent: 8,
                                  bytesPerRow: kenar * 4, space: renk,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        let w = Double(r.genislik), h = Double(r.yukseklik), t = Double(kenar)
        // Çerçevenin kaynakta kapladığı kare: sol üst köşe (x0, y0), kenar k.
        let k = min(w, h) / yakinlik
        let x0 = w / 2 - merkez.x * k - k / 2
        let y0 = h / 2 - merkez.y * k - k / 2
        let s = t / k
        ctx.interpolationQuality = .high
        ctx.clear(CGRect(x: 0, y: 0, width: t, height: t))
        // Core Graphics'te y yukarı doğru: kaynağın üst kenarı hedefte t + y0·s'de.
        ctx.draw(kaynak, in: CGRect(x: -x0 * s, y: t - (h - y0) * s, width: w * s, height: h * s))
        guard let veri = ctx.data else { return nil }
        let n = kenar * kenar * 4
        var cikti = [UInt8](UnsafeBufferPointer(start: veri.bindMemory(to: UInt8.self, capacity: n), count: n))
        cikti.withUnsafeMutableBufferPointer { p in
            for i in stride(from: 0, to: n, by: 4) {
                let a = Int(p[i + 3])
                if a == 0 {
                    p[i] = 0; p[i + 1] = 0; p[i + 2] = 0
                } else if a < 255 {
                    for j in 0..<3 { p[i + j] = UInt8(min(255, (Int(p[i + j]) * 255 + a / 2) / a)) }
                }
            }
        }
        return cikti
    }

    /// Kırpılmış kare → kaydın `icon` alanına yazılacak metin; yazılan PNG
    /// okuyucunun kabul ettiği alt kümede değilse nil.
    public static func ikonMetni(_ r: HamResim, yakinlik: Double, merkez: CGPoint) -> String? {
        guard let rgba = kirp(r, yakinlik: yakinlik, merkez: merkez) else { return nil }
        let png = IkonBicimi.yaz(rgba: rgba, kenar: IkonBicimi.yazmaKenari)
        guard IkonBicimi.oku(png) != nil else { return nil }
        return IkonBicimi.metne(png)
    }
}
