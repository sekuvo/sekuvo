package com.afgover.vault.bt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Gelen klavye bağlantısının kararı ve sihirbazın yeni eşleşeni bulması
 * (B-156, B-182, B-183). Adresler örnek; gerçek cihaz adresi değil.
 */
class BtBaglantiTest {

    private val mac = "00:11:22:33:44:01"
    private val windows = "00:11:22:33:44:02"

    @Test
    fun `secilen bilgisayar her durumda kabul edilir`() {
        assertEquals(GelenBaglanti.KABUL, gelenBaglanti(mac, secilen = mac, sihirbaz = false))
        assertEquals(GelenBaglanti.KABUL, gelenBaglanti(mac, secilen = mac, sihirbaz = true))
        // Daha önce "bu değil" dense de sonradan listeden seçilen kabul edilir.
        assertEquals(
            GelenBaglanti.KABUL,
            gelenBaglanti(mac, secilen = mac, sihirbaz = false, reddedilenler = setOf(mac))
        )
    }

    @Test
    fun `yazma penceresinde secilmeyen bilgisayar sessizce kesilmez, sorulur`() {
        // 23 Ara 2026: Windows seçiliyken gelen Mac sessizce kesiliyordu.
        assertEquals(GelenBaglanti.SOR, gelenBaglanti(mac, secilen = windows, sihirbaz = false))
        // Seçim yokken de: eskiden her eşleşmiş bilgisayar kabul ediliyordu (B-156).
        assertEquals(GelenBaglanti.SOR, gelenBaglanti(windows, secilen = null, sihirbaz = false))
    }

    @Test
    fun `hayir denen bilgisayar bir daha sorulmaz`() {
        assertEquals(
            GelenBaglanti.KES,
            gelenBaglanti(mac, secilen = null, sihirbaz = false, reddedilenler = setOf(mac))
        )
        assertEquals(
            GelenBaglanti.SOR,
            gelenBaglanti(windows, secilen = null, sihirbaz = false, reddedilenler = setOf(mac))
        )
    }

    @Test
    fun `secilen bilgisayara bagliyken araya giren sorulmadan kesilir`() {
        assertEquals(
            GelenBaglanti.KES,
            gelenBaglanti(windows, secilen = mac, sihirbaz = false, bagliBaskasi = true)
        )
        assertEquals(
            GelenBaglanti.KES,
            gelenBaglanti(windows, secilen = null, sihirbaz = true, bagliBaskasi = true)
        )
    }

    @Test
    fun `sihirbazda secim yokken gelen kabul, secim varken baskasi kesilir`() {
        // 23 Ara 2026: yeni eşleşen Windows'un kendi açtığı bağlantı, önceki
        // oturumdan kalan beklenen cihaz (Mac) yüzünden kesildi (B-183).
        assertEquals(GelenBaglanti.KABUL, gelenBaglanti(windows, secilen = null, sihirbaz = true))
        assertEquals(GelenBaglanti.KES, gelenBaglanti(mac, secilen = windows, sihirbaz = true))
    }

    @Test
    fun `adresi okunamayan cihaz secilenle eslesmis sayilmaz`() {
        assertEquals(GelenBaglanti.SOR, gelenBaglanti("", secilen = "", sihirbaz = false))
        assertEquals(GelenBaglanti.KES, gelenBaglanti("", secilen = mac, sihirbaz = true))
    }

    @Test
    fun `listeye yeni giren bilgisayar yeni eslesendir`() {
        val onceki = mapOf(mac to true)
        val simdi = listOf(
            EslesmeKaydi(mac, BtCihazTuru.DIZUSTU, tamam = true),
            EslesmeKaydi(windows, BtCihazTuru.MASAUSTU, tamam = true)
        )
        assertEquals(windows, yeniEslesen(onceki, simdi))
    }

    @Test
    fun `yarim kalan eslesmesi tamamlanan da yeni eslesendir`() {
        // Silinip yeniden eşleştirilen bilgisayar: adres aynı, eşleşme
        // BONDING'den BONDED'a geçti.
        val onceki = mapOf(mac to true, windows to false)
        val simdi = listOf(
            EslesmeKaydi(mac, BtCihazTuru.DIZUSTU, tamam = true),
            EslesmeKaydi(windows, BtCihazTuru.MASAUSTU, tamam = true)
        )
        assertEquals(windows, yeniEslesen(onceki, simdi))
    }

    @Test
    fun `degisiklik yoksa ya da eslesme hala yarimsa yeni eslesen yok`() {
        val onceki = mapOf(mac to true, windows to false)
        val ayni = listOf(
            EslesmeKaydi(mac, BtCihazTuru.DIZUSTU, tamam = true),
            EslesmeKaydi(windows, BtCihazTuru.MASAUSTU, tamam = false)
        )
        assertNull(yeniEslesen(onceki, ayni))
        assertNull(yeniEslesen(onceki, emptyList()))
    }

    @Test
    fun `birden cok yeni cihazda bilgisayar one alinir, adresi bos olan sayilmaz`() {
        val kulaklik = "00:11:22:33:44:03"
        val simdi = listOf(
            EslesmeKaydi(kulaklik, BtCihazTuru.DIGER, tamam = true),
            EslesmeKaydi("", BtCihazTuru.MASAUSTU, tamam = true),
            EslesmeKaydi(windows, BtCihazTuru.MASAUSTU, tamam = true)
        )
        assertEquals(windows, yeniEslesen(emptyMap(), simdi))
        // Bilgisayar yoksa (ör. LE ile eşleşen ve sınıfı okunamayan Windows) ilk yeni.
        assertEquals(kulaklik, yeniEslesen(emptyMap(), simdi.take(1)))
    }
}
