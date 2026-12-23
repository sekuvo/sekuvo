package com.afgover.vault.bt

/**
 * Bir bilgisayar telefona klavye olarak bağlandığında ne yapılacağı.
 * Android'e dokunmayan saf kural: birim testiyle denetlenir.
 */
enum class GelenBaglanti {
    /** Bağlantı kabul edilir; yazılar bu bilgisayara gider. */
    KABUL,

    /** Bağlantı kesilir ve kullanıcıya "buna mı yazılsın?" diye sorulur. */
    SOR,

    /** Bağlantı sessizce kesilir. */
    KES
}

/**
 * @param gelen bağlanan bilgisayarın adresi (okunamadıysa boş)
 * @param secilen kullanıcının bu oturumda seçtiği ya da sihirbazın yeni
 *   eşleştirdiği bilgisayarın adresi; yoksa null
 * @param sihirbaz kurulum sihirbazı açık mı: orada seçim yokken gelen
 *   bilgisayar kabul edilir (yeni eşleşen bilgisayar bağlantıyı çoğu zaman
 *   kendisi başlatır), seçim varken gelen başkası sorulmadan kesilir
 * @param bagliBaskasi telefon şu an başka bir bilgisayara bağlı mı
 * @param reddedilenler kullanıcının bu oturumda "bu değil" dediği adresler
 */
fun gelenBaglanti(
    gelen: String,
    secilen: String?,
    sihirbaz: Boolean,
    bagliBaskasi: Boolean = false,
    reddedilenler: Set<String> = emptySet()
): GelenBaglanti = when {
    gelen.isNotEmpty() && gelen == secilen -> GelenBaglanti.KABUL
    // Kullanıcı seçtiği bilgisayara bağlıyken araya giren sorulmaz.
    bagliBaskasi -> GelenBaglanti.KES
    sihirbaz -> if (secilen == null) GelenBaglanti.KABUL else GelenBaglanti.KES
    gelen in reddedilenler -> GelenBaglanti.KES
    // 💻 ekranı: kullanıcının seçmediği bilgisayara sır gitmez, önce sorulur
    // (dış denetim 3.1.1, B-156).
    else -> GelenBaglanti.SOR
}

/** Eşleşmiş cihaz listesinden bir satır: adres, tür ve eşleşmenin tamamlanıp tamamlanmadığı. */
data class EslesmeKaydi(val adres: String, val tur: BtCihazTuru, val tamam: Boolean)

/**
 * Önceki yoklamadan bu yana eşleşmesi tamamlanan cihaz: listeye yeni
 * giren ya da yarım kalmış (BONDING) eşleşmesi tamamlanan. Birden çoksa
 * bilgisayar olan öne alınır.
 *
 * Kurulum sihirbazı eşleşmeyi sistem yayınından öğreniyordu; 23 Ara 2026'da
 * yayın sihirbaza hiç ulaşmadı ve sihirbaz 3. adımda kaldı (B-183). Sihirbaz
 * artık listeyi ayrıca yoklar ve bu kuralla yeni eşleşeni bulur.
 *
 * @param onceki önceki yoklamada adres → eşleşme tamam mıydı
 */
fun yeniEslesen(onceki: Map<String, Boolean>, simdi: List<EslesmeKaydi>): String? {
    val yeniler = simdi.filter { it.tamam && it.adres.isNotEmpty() && onceki[it.adres] != true }
    return (yeniler.firstOrNull { it.tur.bilgisayarMi } ?: yeniler.firstOrNull())?.adres
}
