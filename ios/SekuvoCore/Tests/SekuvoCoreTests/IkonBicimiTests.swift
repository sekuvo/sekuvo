import CryptoKit
import Foundation
import Testing
@testable import SekuvoCore

/// Kaydın kendi ikonu: `bicim/vektorler/ikon.json` değerleri. Aynı dosyayı
/// Android'de `IkonBicimiTest` okur; değerleri `bicim/uret.py` üretir.
struct IkonBicimiTests {

    static func vektorler() throws -> [String: Any] { try OrtakBicimTests.oku("ikon.json") }

    static func gecerliMetinler() throws -> [String] {
        OrtakBicimTests.nesneler(try vektorler()["gecerli"]).compactMap { $0["metin"] as? String }
    }

    /// Satır satır her pikselin A, R, G, B baytlarının SHA-256'sı (vektör dosyasındaki tanım).
    static func ozet(_ ikon: IkonBicimi.Ikon) -> String {
        var argb = [UInt8](); argb.reserveCapacity(ikon.rgba.count)
        stride(from: 0, to: ikon.rgba.count, by: 4).forEach { i in
            argb += [ikon.rgba[i + 3], ikon.rgba[i], ikon.rgba[i + 1], ikon.rgba[i + 2]]
        }
        return SHA256.hash(data: argb).map { String(format: "%02x", $0) }.joined()
    }

    @Test func gecerliIkonlarOrtakOzetleOkunur() throws {
        let gecerli = OrtakBicimTests.nesneler(try Self.vektorler()["gecerli"])
        #expect(!gecerli.isEmpty)
        for v in gecerli {
            let ad = v["ad"] as? String ?? "?"
            let ikon = try #require(IkonBicimi.metinden(v["metin"] as! String), "okunamadı: \(ad)")
            #expect(ikon.kenar == v["kenar"] as? Int, "\(ad)")
            #expect(ikon.rgba.count == ikon.kenar * ikon.kenar * 4, "\(ad)")
            #expect(Self.ozet(ikon) == v["argb_sha256"] as? String, "\(ad)")
        }
    }

    @Test func gecersizIkonlarOkunmaz() throws {
        let gecersiz = OrtakBicimTests.nesneler(try Self.vektorler()["gecersiz"])
        #expect(gecersiz.count >= 18)
        for v in gecersiz {
            #expect(IkonBicimi.metinden(v["metin"] as! String) == nil, "okunmamalıydı: \(v["ad"] as? String ?? "?")")
        }
    }

    /// java.util.Base64 dolgusuz metni kabul eder, yarım dolguyu etmez; aynısı.
    @Test func base64DolgusuAndroidGibi() throws {
        let metin = try #require(Self.gecerliMetinler().first)
        let dolgusuz = metin.replacingOccurrences(of: "=", with: "")
        if dolgusuz != metin {
            #expect(IkonBicimi.metinden(dolgusuz) != nil)
            let yarim = String(metin.dropLast())
            if yarim.hasSuffix("=") { #expect(IkonBicimi.metinden(yarim) == nil) }
        }
        #expect(IkonBicimi.metinden(metin + "\n") == nil)
        #expect(IkonBicimi.metinden("") == nil)
        #expect(IkonBicimi.metinden(String(repeating: "A", count: IkonBicimi.maxMetin + 4)) == nil)
    }

    @Test func kesikVeBozulmusBaytlarCokertmez() throws {
        let metin = try #require(Self.gecerliMetinler().first)
        let png = [UInt8](try #require(Data(base64Encoded: metin)))
        for n in 0..<png.count { #expect(IkonBicimi.oku(Array(png[0..<n])) == nil) }
        let asil = try #require(IkonBicimi.oku(png))
        for i in stride(from: 0, to: png.count, by: 7) {
            var bozuk = png; bozuk[i] ^= 0x5A
            if let r = IkonBicimi.oku(bozuk) { #expect(r.kenar == asil.kenar) }
        }
    }

    @Test func kayitVerisindeYalnizDoluysaYazilirVeKorunur() throws {
        var d = EntryData()
        #expect(d.json()["icon"] == nil)
        d.icon = "@@@ okunamayan"
        let geri = EntryData(json: d.json())
        #expect(geri.icon == "@@@ okunamayan")
        #expect(IkonBicimi.metinden(geri.icon) == nil)
        #expect(EntryData(json: [:]).icon == "")
    }
}
