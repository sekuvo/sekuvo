import Foundation
import zlib

/// Kaydın kendi ikonu: verinin `icon` alanındaki base64 PNG (bicim/README.md §4).
/// Android `IkonBicimi` ile aynı dar alt küme ve aynı kurallar.
///
/// Okuma sistemin resim çözücülerine (ImageIO) hiç gitmez: saf Swift ve zlib
/// (Android'deki `Inflater` da zlib). Yedekten, aktarımdan ya da başka bir
/// sürümden gelen bir ikon ne içerirse içersin, varabileceği yer ya doğru bir
/// resim ya da "ikon yok"tur. iOS şimdilik ikon yazmaz; okur, gösterir ve
/// kayıtta olduğu gibi korur.
public enum IkonBicimi {

    /// Okunan ikonun kenar sınırları (piksel); yazanlar 128 yazar.
    public static let minKenar = 16
    public static let maxKenar = 256

    /// PNG baytları için üst sınır. En kötü 256×256 RGBA bile altında kalır.
    static let maxBayt = 300_000

    /// Base64 metin için üst sınır (`maxBayt`'ın base64 boyu).
    static let maxMetin = (maxBayt + 2) / 3 * 4

    private static let imza: [UInt8] = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]

    /// Çözülmüş ikon: kenar ve satır satır RGBA baytları (alfa önceden çarpılmamış).
    public struct Ikon: Equatable, Sendable {
        public let kenar: Int
        public let rgba: [UInt8]
    }

    /// Alan metni → ikon; boş, bozuk ya da biçim dışıysa nil.
    public static func metinden(_ metin: String) -> Ikon? {
        guard !metin.isEmpty, metin.utf8.count <= maxMetin else { return nil }
        // Android'in çözücüsü (java.util.Base64) dolgusuz metni de kabul
        // eder, yarım dolguyu etmez. Burada da dolgu hiç yoksa tamamlanır ki
        // iki platform aynı değere aynı cevabı versin.
        var dolu = metin
        if !metin.contains("=") {
            switch metin.utf8.count % 4 {
            case 2: dolu += "=="
            case 3: dolu += "="
            case 1: return nil
            default: break
            }
        }
        guard let png = Data(base64Encoded: dolu) else { return nil }
        return oku([UInt8](png))
    }

    /// PNG baytları → ikon; alt kümenin dışındaki her şey nil.
    public static func oku(_ png: [UInt8]) -> Ikon? {
        guard png.count >= imza.count + 3 * 12 + 13, png.count <= maxBayt else { return nil }
        guard Array(png[0..<imza.count]) == imza else { return nil }
        var p = imza.count
        var kenar = 0
        var bpp = 0
        var idat: [UInt8] = []
        // 0: IHDR beklenir · 1: ilk IDAT · 2: IDAT ya da IEND · 3: IEND okundu
        var asama = 0
        while p < png.count {
            guard asama != 3, png.count - p >= 12 else { return nil }
            let uzunluk = tamsayi(png, p)
            guard uzunluk >= 0, uzunluk <= png.count - p - 12 else { return nil }
            let crc = png.withUnsafeBufferPointer { b in
                UInt32(crc32(0, b.baseAddress! + p + 4, uInt(4 + uzunluk)))
            }
            guard crc == UInt32(bitPattern: Int32(truncatingIfNeeded: tamsayi(png, p + 8 + uzunluk))) else { return nil }
            let veri = p + 8
            switch String(decoding: png[(p + 4)..<(p + 8)], as: Unicode.ASCII.self) {
            case "IHDR":
                guard asama == 0, uzunluk == 13 else { return nil }
                let genislik = tamsayi(png, veri)
                let yukseklik = tamsayi(png, veri + 4)
                guard genislik == yukseklik, (minKenar...maxKenar).contains(genislik) else { return nil }
                guard png[veri + 8] == 8 else { return nil }
                switch png[veri + 9] {
                case 2: bpp = 3
                case 6: bpp = 4
                default: return nil
                }
                // Sıkıştırma, süzgeç yöntemi ve aralık: üçü de 0 olmalı.
                guard png[veri + 10] == 0, png[veri + 11] == 0, png[veri + 12] == 0 else { return nil }
                kenar = genislik
                asama = 1
            case "IDAT":
                guard asama == 1 || asama == 2 else { return nil }
                idat.append(contentsOf: png[veri..<(veri + uzunluk)])
                asama = 2
            case "IEND":
                guard asama == 2, uzunluk == 0 else { return nil }
                asama = 3
            default:
                return nil
            }
            p += 12 + uzunluk
        }
        guard asama == 3 else { return nil }
        let satirBoyu = kenar * bpp
        guard let ham = ac(idat, beklenen: kenar * (1 + satirBoyu)) else { return nil }
        var rgba = [UInt8](repeating: 0, count: kenar * kenar * 4)
        var onceki = [UInt8](repeating: 0, count: satirBoyu)
        var satir = [UInt8](repeating: 0, count: satirBoyu)
        for y in 0..<kenar {
            let o = y * (1 + satirBoyu)
            let f = ham[o]
            guard f <= 4 else { return nil }
            for i in 0..<satirBoyu {
                let x = Int(ham[o + 1 + i])
                let a = i >= bpp ? Int(satir[i - bpp]) : 0
                let b = Int(onceki[i])
                let c = i >= bpp ? Int(onceki[i - bpp]) : 0
                let tahmin: Int
                switch f {
                case 0: tahmin = 0
                case 1: tahmin = a
                case 2: tahmin = b
                case 3: tahmin = (a + b) >> 1
                default: tahmin = paeth(a, b, c)
                }
                satir[i] = UInt8(truncatingIfNeeded: x + tahmin)
            }
            for x in 0..<kenar {
                let i = x * bpp
                let h = (y * kenar + x) * 4
                rgba[h] = satir[i]
                rgba[h + 1] = satir[i + 1]
                rgba[h + 2] = satir[i + 2]
                rgba[h + 3] = bpp == 4 ? satir[i + 3] : 0xFF
            }
            swap(&onceki, &satir)
        }
        return Ikon(kenar: kenar, rgba: rgba)
    }

    private static func paeth(_ a: Int, _ b: Int, _ c: Int) -> Int {
        let p = a + b - c
        let pa = abs(p - a), pb = abs(p - b), pc = abs(p - c)
        return pa <= pb && pa <= pc ? a : (pb <= pc ? b : c)
    }

    /// zlib akışını açar; tam `beklenen` bayt çıkmalı. Eksik, fazla, sonu
    /// (Adler-32) bozuk ya da arkasında bayt kalan akış nil. Çıktı tamponu
    /// sabit olduğu için sıkıştırma bombası belleği şişiremez.
    static func ac(_ veri: [UInt8], beklenen: Int) -> [UInt8]? {
        guard !veri.isEmpty else { return nil }
        var akis = z_stream()
        guard inflateInit_(&akis, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else { return nil }
        defer { inflateEnd(&akis) }
        // Bir bayt fazlası: akış beklenenden uzunsa o bayt dolar ve yakalanır.
        var cikti = [UInt8](repeating: 0, count: beklenen + 1)
        var girdi = veri
        let durum: Int32 = girdi.withUnsafeMutableBufferPointer { g in
            cikti.withUnsafeMutableBufferPointer { c in
                akis.next_in = g.baseAddress
                akis.avail_in = uInt(g.count)
                akis.next_out = c.baseAddress
                akis.avail_out = uInt(c.count)
                return inflate(&akis, Z_FINISH)
            }
        }
        // Z_STREAM_END: akış bitti ve Adler-32 tuttu.
        guard durum == Z_STREAM_END, akis.total_out == uLong(beklenen), akis.avail_in == 0 else { return nil }
        cikti.removeLast()
        return cikti
    }

    private static func tamsayi(_ b: [UInt8], _ i: Int) -> Int {
        Int(Int32(bitPattern: UInt32(b[i]) << 24 | UInt32(b[i + 1]) << 16 | UInt32(b[i + 2]) << 8 | UInt32(b[i + 3])))
    }
}
