package com.afgover.vault.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.afgover.vault.data.EntryType

/**
 * Ana listenin, bir kayda gidip dönünce korunan hâli: arama metni, tür ve
 * etiket süzgeçleri, kaydırma konumu.
 *
 * Bunlar eskiden ana ekranın kendi `remember`'ındaydı. Kayda gidince ekran
 * bileşimden çıkıyor, dönünce baştan kuruluyordu: aranan kayıt ilk sırada
 * değilse kullanıcı her seferinde yeniden arıyordu. Artık ViewModel'de
 * duruyorlar; arama yalnız ✕ ya da silerek temizlenir.
 *
 * Yalnız bellekte: diske, tercihlere ya da sistemin sakladığı ekran durumuna
 * (SavedState) yazılmaz. Kasa kilitlenince [temizle] çağrılır, çünkü aranan
 * metin bir kaydın adını ele verebilir; kilit açılınca liste baştan başlar.
 */
class ListeDurumu {
    var arama by mutableStateOf("")
    var tur by mutableStateOf<EntryType?>(null)
    val etiketler = mutableStateListOf<Long>()

    /** Listenin ilk görünen satırı ve o satırın kaydırma payı (piksel). */
    var ilkSatir = 0
    var ilkSatirPayi = 0

    fun temizle() {
        arama = ""
        tur = null
        etiketler.clear()
        ilkSatir = 0
        ilkSatirPayi = 0
    }
}
