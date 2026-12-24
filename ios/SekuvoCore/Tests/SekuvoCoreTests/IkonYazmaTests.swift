import CoreGraphics
import Foundation
import Testing
@testable import SekuvoCore

/// Resimden ikon: uzantıdan gelen ham resmin denetimi, kırpma ve PNG yazma.
/// Yazılanı her seferinde okuyucu (`IkonBicimi.oku`) da kabul etmeli.
struct IkonYazmaTests {

    /// Dört renkli kare: sol üst kırmızı, sağ üst yeşil, sol alt mavi, sağ alt beyaz (opak).
    static func dortlu(_ kenar: Int) -> HamResim {
        var p = [UInt8](repeating: 0, count: kenar * kenar * 4)
        for y in 0..<kenar {
            for x in 0..<kenar {
                let renk: [UInt8] = switch (x < kenar / 2, y < kenar / 2) {
                case (true, true): [255, 0, 0, 255]
                case (false, true): [0, 255, 0, 255]
                case (true, false): [0, 0, 255, 255]
                case (false, false): [255, 255, 255, 255]
                }
                p.replaceSubrange((y * kenar + x) * 4..<(y * kenar + x) * 4 + 4, with: renk)
            }
        }
        return HamResim(genislik: kenar, yukseklik: kenar, rgba: p)!
    }

    static func piksel(_ rgba: [UInt8], _ kenar: Int, _ x: Int, _ y: Int) -> [UInt8] {
        Array(rgba[(y * kenar + x) * 4..<(y * kenar + x) * 4 + 4])
    }

    /// Süzgeç yuvarlaması için her kanalda ±2 pay.
    static func yakin(_ a: [UInt8], _ b: [UInt8]) -> Bool {
        a.count == b.count && zip(a, b).allSatisfy { abs(Int($0) - Int($1)) <= 2 }
    }

    /// PNG'nin parça adları sırasıyla.
    static func parcalar(_ png: [UInt8]) -> [String] {
        var p = 8, adlar: [String] = []
        while p + 8 <= png.count {
            let n = Int(png[p]) << 24 | Int(png[p + 1]) << 16 | Int(png[p + 2]) << 8 | Int(png[p + 3])
            adlar.append(String(decoding: png[(p + 4)..<(p + 8)], as: Unicode.ASCII.self))
            p += 12 + n
        }
        return adlar
    }

    // MARK: Ham resim denetimi

    @Test func hamResimBoyutuDenetlenir() {
        #expect(HamResim(genislik: 1, yukseklik: 1, rgba: [1, 2, 3, 255]) != nil)
        #expect(HamResim(genislik: 0, yukseklik: 1, rgba: []) == nil)
        #expect(HamResim(genislik: 1025, yukseklik: 1, rgba: [UInt8](repeating: 0, count: 1025 * 4)) == nil)
        #expect(HamResim(genislik: 2, yukseklik: 2, rgba: [UInt8](repeating: 0, count: 15)) == nil)
        #expect(HamResim(genislik: 2, yukseklik: 2, rgba: [UInt8](repeating: 0, count: 17)) == nil)
        #expect(HamResim(genislik: -1, yukseklik: -4, rgba: [UInt8](repeating: 0, count: 16)) == nil)
        #expect(HamResim(genislik: 1024, yukseklik: 1024, rgba: [UInt8](repeating: 0, count: 1024 * 1024 * 4)) != nil)
    }

    @Test func alfayiGecenRenkIndirilir() throws {
        let r = try #require(HamResim(genislik: 1, yukseklik: 1, rgba: [200, 10, 90, 100]))
        #expect(r.rgba == [100, 10, 90, 100])
    }

    // MARK: PNG yazma

    @Test func opakIkonRGBYazilirVeAyniOkunur() throws {
        let r = Self.dortlu(128)
        let png = IkonBicimi.yaz(rgba: r.rgba, kenar: 128)
        #expect(Self.parcalar(png) == ["IHDR", "IDAT", "IEND"])
        #expect(png[8 + 8 + 9] == 2)  // renk türü: RGB
        let ikon = try #require(IkonBicimi.oku(png))
        #expect(ikon.kenar == 128)
        #expect(ikon.rgba == r.rgba)
    }

    @Test func saydamIkonRGBAYazilirVeAyniOkunur() throws {
        var p = [UInt8](repeating: 0, count: 16 * 16 * 4)
        for i in stride(from: 0, to: p.count, by: 4) {
            p[i] = UInt8(i % 251); p[i + 1] = UInt8(i % 13); p[i + 2] = 77; p[i + 3] = UInt8(i % 256)
        }
        let png = IkonBicimi.yaz(rgba: p, kenar: 16)
        #expect(png[8 + 8 + 9] == 6)  // renk türü: RGBA
        #expect(try #require(IkonBicimi.oku(png)).rgba == p)
    }

    @Test func enKotuGurultuBileSinirinAltinda() throws {
        var g = SystemRandomNumberGenerator()
        let p = (0..<(256 * 256 * 4)).map { _ in UInt8.random(in: 0...255, using: &g) }
        let png = IkonBicimi.yaz(rgba: p, kenar: 256)
        #expect(png.count <= IkonBicimi.maxBayt)
        #expect(try #require(IkonBicimi.oku(png)).rgba == p)
        // Metin yolu: base64 → okuyucu.
        #expect(IkonBicimi.metinden(IkonBicimi.metne(png))?.rgba == p)
    }

    // MARK: Kırpma

    @Test func yakinlikBirdeYonlerDogru() throws {
        let cikti = try #require(IkonKirpma.kirp(Self.dortlu(256), yakinlik: 1, merkez: .zero))
        #expect(Self.yakin(Self.piksel(cikti, 128, 32, 32), [255, 0, 0, 255]))
        #expect(Self.yakin(Self.piksel(cikti, 128, 96, 32), [0, 255, 0, 255]))
        #expect(Self.yakin(Self.piksel(cikti, 128, 32, 96), [0, 0, 255, 255]))
        #expect(Self.yakin(Self.piksel(cikti, 128, 96, 96), [255, 255, 255, 255]))
    }

    @Test func kaydirincaSolUstCeyrekGorulur() throws {
        let r = Self.dortlu(256)
        // Yakınlık 2: çerçeve kaynağın 128×128'ini görür; sınır ±0,5.
        let m = IkonKirpma.sinirla(CGPoint(x: 3, y: 3), yakinlik: 2, r)
        #expect(m == CGPoint(x: 0.5, y: 0.5))
        let cikti = try #require(IkonKirpma.kirp(r, yakinlik: 2, merkez: m))
        for (x, y) in [(5, 5), (64, 64), (120, 120), (120, 5), (5, 120)] {
            #expect(Self.yakin(Self.piksel(cikti, 128, x, y), [255, 0, 0, 255]), "\(x),\(y)")
        }
    }

    @Test func enAzYakinliktaBoslukSaydam() throws {
        // 200×100: en az yakınlık 0,5; resim çerçevenin ortasında, üst ve alt saydam.
        let r = try #require(HamResim(genislik: 200, yukseklik: 100,
                                      rgba: [UInt8](repeating: 255, count: 200 * 100 * 4)))
        #expect(IkonKirpma.enAzYakinlik(r) == 0.5)
        #expect(IkonKirpma.sinirla(CGPoint(x: 1, y: 1), yakinlik: 0.5, r) == CGPoint(x: 0, y: 0.25))
        let cikti = try #require(IkonKirpma.kirp(r, yakinlik: 0.5, merkez: .zero))
        #expect(Self.piksel(cikti, 128, 64, 10) == [0, 0, 0, 0])
        #expect(Self.yakin(Self.piksel(cikti, 128, 64, 64), [255, 255, 255, 255]))
        #expect(Self.piksel(cikti, 128, 64, 120) == [0, 0, 0, 0])
    }

    @Test func buyukKucultmeOrtalanir() throws {
        // 1 piksellik dama tahtası sekizde bire inince gri olmalı, desen kalmamalı.
        var p = [UInt8](repeating: 255, count: 1024 * 1024 * 4)
        for y in 0..<1024 {
            for x in 0..<1024 where (x + y) % 2 == 0 {
                let i = (y * 1024 + x) * 4
                p[i] = 0; p[i + 1] = 0; p[i + 2] = 0
            }
        }
        let r = try #require(HamResim(genislik: 1024, yukseklik: 1024, rgba: p))
        let cikti = try #require(IkonKirpma.kirp(r, yakinlik: 1, merkez: .zero))
        let kirmizi = stride(from: 0, to: cikti.count, by: 4).map { Int(cikti[$0]) }
        #expect(kirmizi.min()! >= 90 && kirmizi.max()! <= 165, "\(kirmizi.min()!)…\(kirmizi.max()!)")
    }

    @Test func dugmeylaYakinlastirmaOrtayiKorur() {
        let r = Self.dortlu(256)
        var (m, y) = (CGPoint(x: 0.2, y: -0.1), 2.0)
        (m, y) = IkonKirpma.donustur(merkez: m, yakinlik: y, oran: IkonKirpma.adim, r)
        #expect(y == 2.5)
        #expect(abs(m.x - 0.25) < 1e-9 && abs(m.y + 0.125) < 1e-9)
        // Alt ve üst sınırlar.
        #expect(IkonKirpma.donustur(merkez: .zero, yakinlik: 1, oran: 100, r).yakinlik == IkonKirpma.enCokYakinlik)
        #expect(IkonKirpma.donustur(merkez: .zero, yakinlik: 1, oran: 0.01, r).yakinlik == 1)
    }

    @Test func odakYerindeKalir() {
        // Çerçevenin sağ üst köşesine yakın bir odak: yakınlaşınca o noktanın
        // altındaki kaynak noktası değişmemeli.
        let r = Self.dortlu(512)
        let odak = CGPoint(x: 0.3, y: -0.2)
        let (m0, y0) = (CGPoint(x: 0.1, y: 0.05), 1.5)
        let (m1, y1) = IkonKirpma.donustur(merkez: m0, yakinlik: y0, oran: 1.6, odak: odak, r)
        // Odaktaki kaynak noktası: ortadan (odak − merkez) · kısa kenar / yakınlık.
        func kaynak(_ m: CGPoint, _ y: Double) -> CGPoint {
            CGPoint(x: 256 + (odak.x - m.x) * 512 / y, y: 256 + (odak.y - m.y) * 512 / y)
        }
        let a = kaynak(m0, y0), b = kaynak(m1, y1)
        #expect(abs(a.x - b.x) < 1e-6 && abs(a.y - b.y) < 1e-6)
    }

    @Test func kirpilanIkonMetneYazilirVeOkunur() throws {
        let r = Self.dortlu(300)
        let metin = try #require(IkonKirpma.ikonMetni(r, yakinlik: 1.3, merkez: CGPoint(x: 0.05, y: -0.1)))
        let ikon = try #require(IkonBicimi.metinden(metin))
        #expect(ikon.kenar == IkonBicimi.yazmaKenari)
        #expect(ikon.rgba == IkonKirpma.kirp(r, yakinlik: 1.3, merkez: CGPoint(x: 0.05, y: -0.1)))
    }
}
