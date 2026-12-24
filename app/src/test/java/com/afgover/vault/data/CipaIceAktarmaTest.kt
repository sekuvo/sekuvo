package com.afgover.vault.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * İçe aktarmada araç çıpası: kasada en çok bir çıpa olur ve çıpa kayıt
 * sayılmaz. Yalnız çıpa taşıyan bir yedek "tümünü değiştir" ile kasayı
 * boşaltıyordu; "ekle" ikinci bir çıpa satırı açıyordu (ikinci tur denetim).
 * Depo bu ayrımla çalışır: çıpa dışında kayıt yoksa zarf boştur.
 *
 * Çıpayı yalnız "tümünü değiştir" getirir. Ekleme kipindeki zarf çoğunlukla
 * bilgisayardaki aktarım aracından gelir; değiştirilmiş bir araç kendi
 * özetini çıpa diye koyabiliyordu.
 */
class CipaIceAktarmaTest {

    private fun kayit(baslik: String, guncel: Long = 0, capa: Boolean = false) = DecryptedEntry(
        id = 0,
        type = EntryType.NOTE,
        title = baslik,
        data = EntryData(notes = baslik),
        createdAt = 0,
        updatedAt = guncel,
        anchor = capa
    )

    @Test
    fun `yalniz cipa tasiyan yedekte kayit yok`() {
        val yedek = listOf(kayit("aktar.html", capa = true))
        val (kayitlar, capa) = VaultRepository.capayiAyir(yedek, replace = true)
        assertTrue(kayitlar.isEmpty())
        assertEquals("aktar.html", capa?.title)

        val (ekle, ekleCapa) = VaultRepository.capayiAyir(yedek, replace = false)
        assertTrue(ekle.isEmpty())
        assertNull(ekleCapa)
    }

    @Test
    fun `tumunu degistirde birden cok cipadan en yenisi kalir`() {
        val (kayitlar, capa) = VaultRepository.capayiAyir(
            listOf(
                kayit("eski", guncel = 100, capa = true),
                kayit("not"),
                kayit("yeni", guncel = 300, capa = true),
                kayit("orta", guncel = 200, capa = true)
            ),
            replace = true
        )
        assertEquals(listOf("not"), kayitlar.map { it.title })
        assertEquals("yeni", capa?.title)
    }

    @Test
    fun `ekleme kipi cipayi hic almaz`() {
        // Değiştirilmiş bir aracın zarfı: gerçek kayıt + ileri tarihli çıpa.
        val (kayitlar, capa) = VaultRepository.capayiAyir(
            listOf(
                kayit("Sunucu SSH"),
                kayit("sahte-ozet", guncel = Long.MAX_VALUE, capa = true)
            ),
            replace = false
        )
        assertEquals(listOf("Sunucu SSH"), kayitlar.map { it.title })
        assertNull(capa)
    }

    @Test
    fun `cipasiz yedekte kayitlarin hepsi kalir`() {
        for (replace in listOf(true, false)) {
            val (kayitlar, capa) = VaultRepository.capayiAyir(listOf(kayit("bir"), kayit("iki")), replace)
            assertEquals(listOf("bir", "iki"), kayitlar.map { it.title })
            assertNull(capa)
        }
    }
}
