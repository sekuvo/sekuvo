package com.afgover.vault.ime

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import com.afgover.vault.R
import com.afgover.vault.VaultApp
import com.afgover.vault.core.VaultSession
import com.afgover.vault.data.DecryptedEntry
import com.afgover.vault.data.UsageEvent
import com.afgover.vault.data.UsageKind
import com.afgover.vault.data.EntrySort
import com.afgover.vault.data.EntryType
import com.afgover.vault.data.sortedBy
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.afgover.vault.core.AppLocale
import android.content.Context

/**
 * Vault Klavyesi: herhangi bir uygulamada kayıtlı kullanıcı adı, şifre, kart
 * bilgisi vb. alanları doğrudan odaklanılan metin kutusuna yazar.
 *
 * Şifre değerleri ekranda gösterilmez; yalnızca alan etiketleri listelenir.
 *
 * Kasa kilitliyken listede **yalnızca "hızlı erişim" işaretli kayıtlar** çıkar;
 * bunlar Keystore'daki ayrı anahtarla çözülür, ana parola gerekmez. Geri kalan
 * her şey için 🔓 ile kilit açılır (parola/parmak izi) — kilit açık kaldığı
 * sürece (ekran kapanana kadar) tekrar sorulmaz.
 *
 * Kayıt sayısı arttığında listeyi taramak yerine son kullanılanlar en üstte
 * durur; 🔍 ile de arama yapılır. Klavye kendi metin kutusuna yazamadığı için
 * arama harfleri klavyenin kendi tuş ızgarasından gelir.
 */
class VaultImeService : InputMethodService() {

    // Seçili uygulama dili cihaz dilinden bağımsızdır; her Context açılışında
    // yapılandırmaya bindirilir (AppLocale).
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }


    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** Son `refresh()` anı: `onStartInputView` ve `onWindowShown` art arda gelince kasa iki kez çözülmesin. */
    private var sonTazeleme = 0L
    /** Süren liste yüklemesi; yenisi gelince ya da kilitte iptal edilir. */
    private var tazelemeIsi: Job? = null

    override fun onCreate() {
        super.onCreate()
        // Klavye görünürken kasa kilitlenirse (katlanan ekran, çoklu pencere)
        // çözülmüş kayıtlar bellekte kalmasın. Seçili kayıt da düşer: alan
        // düğmeleri değeri taşıyor ve kilitten sonra korumalı kaydın
        // değerleri yazılmaya devam ediyordu (ikinci tur denetim). Pencere
        // açıksa liste hemen boşalır, sonra hızlı erişim kopyalarıyla kurulur.
        scope.launch {
            VaultSession.unlocked.collect { acik ->
                if (!acik && !locked) {
                    selected = null
                    entries = emptyList()
                    locked = true
                    kilittenKalanAramayiSil()
                    if (isInputViewShown) {
                        render()
                        refresh()
                    } else {
                        tazelemeIsi?.cancel()
                    }
                }
            }
        }
    }

    /**
     * `attachBaseContext` yalnız BİR KEZ çalışır; servis ayakta kalırken
     * kullanıcı dili değiştirirse klavye eski dilde kalırdı (denetim).
     * Metinler her seferinde sarılmış context'ten okunur ve dil değişmişse
     * girdi görünümü yeniden kurulur.
     */
    private fun yerel(): Context = AppLocale.wrap(baseContext)

    private var uygulananDil: String? = null

    /**
     * Görünüm kurulurken geçerli olan gece/gündüz kipi. Renkler artık temayı
     * izliyor (values-night); kip servis ayaktayken değişirse kurulu görünüm
     * eski paletle kalırdı — dil değişimindeki bayatlama sorununun aynısı.
     */
    private var uygulananGece: Int? = null

    private fun geceKipi(): Int =
        resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK

    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var searchRow: LinearLayout
    private lateinit var searchLabel: TextView
    private lateinit var keyGrid: LinearLayout
    /** Arama tuş ızgarası açık mı (aramanın kendisi [query]'de). */
    private var searching: Boolean = false

    /**
     * Arama metni bir alan bitip yenisi başlayınca ve klavye kapanıp açılınca
     * KORUNUR (kullanıcı isteği): formda kullanıcı adını yazıp parola alanına
     * geçen kullanıcı aynı kaydı yeniden aramak zorunda kalıyordu. Yalnız ✕
     * ya da silerek temizlenir; bir de kasa kilitlenince ([aramaNesli]).
     * Bellekte durur, hiçbir yere yazılmaz.
     */
    private var query: String = ""

    /**
     * [query] son yazıldığında geçerli olan kilit nesli
     * ([VaultSession.generation]). Ekran her kapandığında kilit çağrılır ve
     * nesil artar, kasa zaten kilitliyken bile: arada ekran kapandıysa arama
     * silinir ([kilittenKalanAramayiSil]). Aranan metin bir kaydın adını ele
     * verebilir; telefonu sonra eline alan onu klavyede görmemeli.
     */
    private var aramaNesli: Int = 0
    private lateinit var scroll: ScrollView




    private var entries: List<DecryptedEntry> = emptyList()
    private var locked: Boolean = true
    private var selected: DecryptedEntry? = null

    /**
     * "Gündelik" süzgeci: yalnız [EntryType.EVERYDAY] kayıtları göster.
     *
     * Klavyede en sık aranan şey ad, telefon, e-posta, adres — yani formların
     * istediği gündelik bilgiler; parolalar zaten otomatik doldurmadan geliyor.
     * Süzgeç klavye kapanınca sıfırlanmaz, çünkü bir formu doldururken klavye
     * birkaç kez açılıp kapanıyor ve seçimi her seferinde yeniden yapmak
     * özelliğin kendisini götürürdü.
     */
    private var everydayOnly: Boolean = false
    private var everydayButton: Button? = null


    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = ContextCompat.getColor(this, res)

    /**
     * Klavye, sistemin alttaki çubuğunun (3 tuşlu gezinme, jest çizgisi ya
     * da klavye açıkken çıkan geri/klavye değiştir çubuğu) ÜSTÜNDE durur.
     *
     * Android 15'ten beri targetSdk 35+ uygulamaların klavye penceresi de
     * kenardan kenara çiziliyor: sistem alttaki çubuk kadar boşluğu artık
     * kendisi bırakmıyor ve arama açıkken son tuş sırası çubuğun altında
     * kalıyordu. Boşluk sabit bir dp değil, cihazın o an bildirdiği değer;
     * markaya, gezinme kipine, yatay ekrana ve çentiğe göre değişiyor.
     * Boşluğu sistemin kendisi bıraktığı eski sürümlerde buraya boşluk
     * ulaşmaz (Android 14'te klavye eskisiyle piksel piksel aynı), çift
     * boşluk olmaz.
     */
    private fun sistemCubuklarininUstundeDur(v: View) {
        val kenar = dp(8)
        ViewCompat.setOnApplyWindowInsetsListener(v) { gorunum, insets ->
            // systemBars: gezinme çubuğu ve klavyenin kendi geri/değiştir
            // çubuğu (captionBar olarak gelir). Yatay ekranda çubuk ve
            // çentik yanda kalabilir.
            val cubuk = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            // Çubuğu gizlenmiş jest kipinde de alttan kaydırma alanı
            // sistemindir; tuşlar oraya oturmasın. Yalnız Android 15+:
            // öncesinde bu alanı sistem zaten boş bırakıyordu ve eski
            // sürümler jest alanını tüketmeden de iletebildiği için boşluk
            // iki kez sayılabilirdi.
            val jest = if (Build.VERSION.SDK_INT >= 35) {
                insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom
            } else 0
            gorunum.setPadding(
                kenar + cubuk.left,
                kenar,
                kenar + cubuk.right,
                kenar + maxOf(cubuk.bottom, jest)
            )
            // Alttaki düğmeleri sistem mi çiziyor? Dokunulabilir alan var ama
            // klavyenin kendi çubuğu (captionBar) yoksa evet: 3 tuşlu
            // gezinme. Jest kipinde klavyenin kendi çubuğu da dokunulabilir
            // sayıldığı için tappableElement tek başına yetmiyor (ölçüldü).
            cubukSimgeleriniUydur(
                sistemDugmeleri =
                    insets.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom > 0 &&
                        insets.getInsets(WindowInsetsCompat.Type.captionBar()).bottom == 0
            )
            WindowInsetsCompat.CONSUMED
        }
        // setInputView ile sonradan takılan görünüm de boşlukları alsın.
        v.doOnAttach { ViewCompat.requestApplyInsets(it) }
    }

    /**
     * Çubuk simgeleri klavye zemininde okunsun. Yalnız Android 15+: klavye
     * zemini çubuğun arkasına orada uzanıyor. Öncesinde çubuğu sistem kendi
     * zemininde çiziyor; ona dokunulmaz.
     *
     * Jest kipinde geri/klavye değiştir çubuğunu klavye penceresi kendisi
     * çizer ve simge rengini buradan alır: açık temada koyu simge. 3 tuşlu
     * gezinmede düğmeleri sistem ya da başlatıcı çizer; Pixel başlatıcısı
     * klavye açıkken onları her durumda beyaz çiziyor (Gboard'da da aynı) ve
     * açık zeminde kayboluyorlardı. Orada sistemin varsayılanı kalır:
     * çubuğun arkasında koyu yarı saydam perde, açık simge.
     */
    private fun cubukSimgeleriniUydur(sistemDugmeleri: Boolean) {
        if (Build.VERSION.SDK_INT < 35) return
        val w = window?.window ?: return
        val koyuSimge = !sistemDugmeleri &&
            geceKipi() != android.content.res.Configuration.UI_MODE_NIGHT_YES
        val denetci = WindowCompat.getInsetsController(w, w.decorView)
        // isAppearanceLightNavigationBars: açık çubuk = koyu simge.
        if (denetci.isAppearanceLightNavigationBars != koyuSimge) {
            denetci.isAppearanceLightNavigationBars = koyuSimge
        }
    }

    override fun onCreateInputView(): View {
        uygulananDil = AppLocale.currentTag(this)
        uygulananGece = geceKipi()
        // Klavye penceresi kasa içeriğini gösterebiliyor; ekran görüntüsü ve
        // ekran kaydına kapat (uygulama ekranlarındaki FLAG_SECURE ile aynı).
        window?.window?.setFlags(
            android.view.WindowManager.LayoutParams.FLAG_SECURE,
            android.view.WindowManager.LayoutParams.FLAG_SECURE
        )
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.ime_background))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        sistemCubuklarininUstundeDur(root)

        // Üst çubuk
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "🔐 Sekuvo"
            setTextColor(color(R.color.ime_accent))
            setTypeface(null, Typeface.BOLD)
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        // Gündelik süzgeci Sekuvo adının hemen yanında: listeyi daraltan tek
        // düğme, aramadan önce gelir çünkü çoğu durumda aramanın yerine geçer.
        everydayButton = flatButton(yerel().getString(R.string.type_everyday)) {
            everydayOnly = !everydayOnly
            selected = null
            applyEverydayLook()
            render()
        }
        header.addView(everydayButton)
        applyEverydayLook()
        header.addView(flatButton("🔍") { toggleSearch() })
        header.addView(flatButton(yerel().getString(R.string.ime_switch_keyboard)) { switchBackToKeyboard() })
        // Basılı tutunca sistem klavyesindeki gibi silmeye devam eder.
        header.addView(repeatingButton("⌫") {
            currentInputConnection?.deleteSurroundingText(1, 0)
            haptic()
        })
        header.addView(flatButton("⌄") { requestHideSelf(0) })
        root.addView(header)

        // Arama satırı (yalnızca arama açıkken görünür)
        searchLabel = TextView(this).apply {
            setTextColor(color(R.color.ime_text))
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        // Tuşlar kapalıyken arama metnine dokunmak onları yeniden açar.
        searchLabel.setOnClickListener { if (!searching) toggleSearch() }
        searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setBackgroundColor(color(R.color.ime_surface))
            setPadding(dp(12), dp(6), dp(6), dp(6))
            addView(searchLabel)
            addView(repeatingButton("⌫") { backspaceQuery(); haptic() })
            addView(flatButton("✕") { clearSearch() })
        }
        root.addView(searchRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(4), 0, dp(4)) })

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll = ScrollView(this).apply {
            // Ağırlık yalnız taşmada iş görür: klavye sığmazsa (yatay ekran,
            // kısa telefon) en alttaki tuşlar ve çubuk boşluğu kesilmez,
            // liste kısalır. Sığdığında yükseklik aynen 220 dp kalır.
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220), 1f
            )
            addView(content)
        }
        root.addView(scroll)

        keyGrid = buildKeyGrid()
        root.addView(keyGrid)

        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Dil değiştiyse görünümdeki metinler, tema değiştiyse renkler
        // bayattır: baştan kur.
        val simdikiDil = AppLocale.currentTag(this)
        val simdikiGece = geceKipi()
        if ((uygulananDil != null && uygulananDil != simdikiDil) ||
            (uygulananGece != null && uygulananGece != simdikiGece)
        ) {
            setInputView(onCreateInputView())
        }
        uygulananDil = simdikiDil
        uygulananGece = simdikiGece
        selected = null
        // Arama korunur, yalnız tuş ızgarası kapanır: yeni alanda sıradaki iş
        // sonuçlardan kaydı seçmek. Arama doluysa satırı (metin, ⌫, ✕)
        // görünür kalır; ekran arada kapandıysa arama silinir.
        searching = false
        kilittenKalanAramayiSil()
        applySearchVisibility()
        refresh()
    }

    /**
     * Her gösterimde kilit durumu YENİDEN okunur ve liste tazelenir. Tek yönlü
     * (yalnız kilitli→açık) tazeleme, kasa açıkken ekran kapanıp klavye tekrar
     * açıldığında eski çözülmüş kayıtları ekranda bırakıyordu (denetim).
     */
    override fun onWindowShown() {
        super.onWindowShown()
        kilittenKalanAramayiSil()
        // onStartInputView az önce tazelediyse ikinci çözme gereksiz.
        if (SystemClock.uptimeMillis() - sonTazeleme > 300) refresh()
    }

    /** Pencere gizlenince çözülmüş kayıtları bellekte tutma. */
    override fun onWindowHidden() {
        super.onWindowHidden()
        // Süren yükleme de durur: bitince listeyi belleğe geri koyardı.
        tazelemeIsi?.cancel()
        selected = null
        entries = emptyList()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    /**
     * Kilitliyken yalnızca hızlı erişim kopyaları okunur; ana blob'a
     * dokunulmaz, yani korumalı kayıtlar kilitliyken çözülemez.
     */
    private fun refresh() {
        sonTazeleme = SystemClock.uptimeMillis()
        val key = VaultSession.key()
        locked = key == null
        // Önceki yükleme biter bitmez bunun üstüne yazardı: kilitten önce
        // başlayıp sonra biten bir yükleme korumalı kayıtları kilitli
        // klavyeye getirebilirdi.
        tazelemeIsi?.cancel()
        tazelemeIsi = scope.launch {
            val repo = (application as VaultApp).repository
            val yuklenen = withContext(Dispatchers.IO) {
                (if (key == null) repo.getQuickDecrypted() else repo.getVisibleDecrypted(key))
                    // Klavye HER ZAMAN öncelik numarasına göre dizer, uygulama
                    // listesinin sırasına bakmaksızın (kullanıcı kararı):
                    // burada aranan şey "hangi kayda en sık uzanıyorum",
                    // ve cevabı kullanıcının verdiği numara veriyor. Süzgeç
                    // açıkken de kapalıyken de aynı kural işler.
                    .sortedBy(EntrySort.MANUAL)
            }
            // Yükleme sürerken kilitlendiyse açık kasanın listesi gösterilmez.
            if (key != null && !VaultSession.isUnlocked) return@launch
            entries = yuklenen
            render()
        }
    }

    private fun render() {
        // Kayıt seçiliyken arama satırı ve tuşlar gizlenir
        applySearchVisibility()
        content.removeAllViews()
        val current = selected
        if (current != null) {
            renderFields(current)
            return
        }

        if (locked) {
            content.addView(hint(yerel().getString(R.string.ime_locked_quick_only)))
            content.addView(actionButton(yerel().getString(R.string.ime_unlock_all)) { startUnlock() })
        }

        if (entries.isEmpty()) {
            content.addView(
                hint(
                    if (locked) yerel().getString(R.string.ime_no_quick_entries)
                    else yerel().getString(R.string.ime_no_entries)
                )
            )
            return
        }

        val matches = filtered()
        if (matches.isEmpty()) {
            // Arama boşken eşleşme yoksa sebep süzgeçtir; kullanıcıya boş bir
            // arama sonucu göstermek yanlış yere baktırırdı.
            content.addView(
                hint(
                    if (query.isEmpty()) yerel().getString(R.string.ime_no_everyday)
                    else yerel().getString(R.string.ime_no_match, query)
                )
            )
            return
        }
        matches.forEach { content.addView(entryButton(it)) }
    }

    private fun renderFields(entry: DecryptedEntry) {
        content.addView(actionButton(yerel().getString(R.string.ime_back_to_list, entry.title)) {
            selected = null
            render()
        })
        entry.data.fields().forEach { alan ->
            val gosterilen = alan.customLabel ?: getString(alan.key!!.labelRes)
            content.addView(actionButton(yerel().getString(R.string.ime_write_field, gosterilen)) {
                // commitText false dönerse (bağlantı yok) yazma olmamıştır;
                // günlüğe 'yazıldı' düşme (denetim).
                val yazildi = currentInputConnection?.commitText(alan.value, 1) == true
                // Günlüğe KARARLI ad yazılır, ekrandaki çeviri değil.
                if (yazildi) logUsage(entry.id, alan.stableName)
            })
        }
    }

    /**
     * Klavyeden yazma günlüğe düşer. Kasa kilitliyken (hızlı erişim kayıtları)
     * olay Keystore tamponuna yazılır ve ilk kilit açılışında günlüğe taşınır.
     */
    private fun logUsage(entryId: Long, label: String) {
        val target = currentInputEditorInfo?.packageName
        val app = VaultApp.from(this)
        scope.launch(Dispatchers.IO) {
            app.usageLog.record(
                UsageEvent(
                    entryId,
                    UsageKind.KLAVYE_YAZILDI,
                    System.currentTimeMillis(),
                    label,
                    target
                )
            )
        }
    }

    private fun entryButton(entry: DecryptedEntry): Button =
        actionButton(entry.title) {
            selected = entry
            render()
        }

    /**
     * Önce tür süzgeci (Gündelik), sonra arama. Sıra önemli: süzgeç açıkken
     * arama da yalnız gündelik kayıtlarda gezsin, kapatınca hepsinde.
     */
    private fun filtered(): List<DecryptedEntry> {
        val base = if (everydayOnly) entries.filter { it.type == EntryType.EVERYDAY } else entries
        if (query.isEmpty()) return base
        val needle = normalize(query)
        return base.filter { entry ->
            normalize(entry.title).contains(needle) ||
                normalize(entry.data.username).contains(needle) ||
                normalize(entry.data.url).contains(needle)
        }
    }

    private fun normalize(text: String): String = text.lowercase()
        .replace("ı", "i").replace("İ", "i").replace("ş", "s").replace("ğ", "g")
        .replace("ü", "u").replace("ö", "o").replace("ç", "c")

    // --- Arama tuşları ---------------------------------------------------

    /**
     * 🔍 yalnız tuş ızgarasını açıp kapatır, aramayı SİLMEZ. Arama doluyken
     * kapatılırsa satırı görünür kalır: liste neye göre süzülüyor hep
     * görünsün. Silmenin yolu ✕ ([clearSearch]) ya da ⌫.
     */
    private fun toggleSearch() {
        searching = !searching
        applySearchVisibility()
        render()
    }

    /** ✕: aramayı siler, satırı ve tuşları kapatır. */
    private fun clearSearch() {
        query = ""
        searching = false
        applySearchVisibility()
        render()
    }

    /** Arama yazıldığından beri kasa kilitlendiyse (ekran kapandıysa) aramayı sil. */
    private fun kilittenKalanAramayiSil() {
        if (query.isNotEmpty() && aramaNesli != VaultSession.generation) {
            query = ""
            searching = false
        }
    }

    private fun applySearchVisibility() {
        // Satır arama doluyken de görünür (süzgecin kendisi ve ✕ orada);
        // tuşlar yalnız 🔍 açıkken. Kayıt seçiliyken ikisi de gizlenir.
        val satir = selected == null && (searching || query.isNotEmpty())
        val tuslar = selected == null && searching
        searchRow.visibility = if (satir) View.VISIBLE else View.GONE
        keyGrid.visibility = if (tuslar) View.VISIBLE else View.GONE
        // Ağırlık: sığmayınca kısalan liste olsun, tuşlar değil (onCreateInputView).
        scroll.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            when {
                tuslar -> dp(120)
                // Yalnız satır varken klavye düz listeyle aynı boyda kalsın.
                satir -> dp(220) - searchRowHeight()
                else -> dp(220)
            },
            1f
        )
        updateSearchLabel()
    }

    /** Arama satırının kapladığı yükseklik (kenar boşlukları dahil). */
    private fun searchRowHeight(): Int {
        if (searchRow.height == 0) {
            searchRow.measure(
                View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
        }
        val yukseklik = if (searchRow.height > 0) searchRow.height else searchRow.measuredHeight
        return yukseklik + dp(8)
    }

    private fun updateSearchLabel() {
        searchLabel.text = query.ifEmpty { yerel().getString(R.string.ime_search_hint) }
        searchLabel.alpha = if (query.isEmpty()) 0.6f else 1f
    }

    private fun appendToQuery(ch: String) {
        query += ch
        aramaNesli = VaultSession.generation
        updateSearchLabel()
        render()
    }

    private fun backspaceQuery() {
        if (query.isEmpty()) return
        query = query.dropLast(1)
        updateSearchLabel()
        render()
    }

    /**
     * Aramaya özel küçük tuş ızgarası. Türkçe harfler aramada zaten ASCII
     * karşılığına indirgendiği için düz QWERTY yeterli.
     */
    private fun buildKeyGrid(): LinearLayout {
        val rows = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            rows.forEach { row ->
                addView(LinearLayout(this@VaultImeService).apply {
                    orientation = LinearLayout.HORIZONTAL
                    row.forEach { ch ->
                        addView(keyButton(ch.toString()), LinearLayout.LayoutParams(
                            0, dp(38), 1f
                        ).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
                    }
                })
            }
        }
    }

    private fun keyButton(ch: String): Button =
        Button(this).apply {
            text = ch
            isAllCaps = false
            textSize = 14f
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setTextColor(color(R.color.ime_text))
            setBackgroundColor(color(R.color.ime_surface))
            setOnClickListener { appendToQuery(ch); haptic() }
        }
    // --- Ortak görünümler ------------------------------------------------

    private fun hint(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color(R.color.ime_text))
        setPadding(dp(8), dp(16), dp(8), dp(8))
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(color(R.color.ime_accent))
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setPadding(dp(8), dp(8), dp(8), dp(2))
    }

    /**
     * Süzgecin açık olduğu düğmenin KENDİSİNDE görünür: ayrı bir gösterge
     * satırı klavyenin zaten dar olan yüksekliğinden çalardı.
     */
    private fun applyEverydayLook() {
        everydayButton?.apply {
            setTextColor(color(if (everydayOnly) R.color.ime_accent else R.color.ime_text))
            setTypeface(null, if (everydayOnly) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun flatButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(color(R.color.ime_text))
            setBackgroundColor(Color.TRANSPARENT)
            minWidth = dp(48)
            minimumWidth = dp(48)
            setOnClickListener { onClick() }
        }

    /**
     * Kısa dokunsal geri bildirim. Sistem klavyeleri gibi: silme her
     * karakterde hissedilir. Cihazın dokunsal geri bildirimi kapalıysa
     * sessizce hiçbir şey olmaz (kullanıcı ayarına saygı).
     */
    private fun haptic() {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager)
                .defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
        }
        if (!vibrator.hasVibrator()) return
        runCatching {
            vibrator.vibrate(
                android.os.VibrationEffect.createOneShot(
                    12L,
                    android.os.VibrationEffect.DEFAULT_AMPLITUDE
                )
            )
        }
    }

    /**
     * Basılı tutuldukça eylemi tekrarlayan düğme (silme tuşu). Sistem
     * klavyelerindeki davranış: 400 ms bekle, sonra 55 ms'de bir tekrarla.
     */
    private fun repeatingButton(label: String, onAction: () -> Unit): Button =
        flatButton(label) { onAction() }.apply {
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var repeater: Runnable? = null
            var repeated = false
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        repeated = false
                        val r = object : Runnable {
                            override fun run() {
                                repeated = true
                                onAction()
                                handler.postDelayed(this, 55)
                            }
                        }
                        repeater = r
                        handler.postDelayed(r, 400)
                        // false: tekrar başlamazsa parmak kalkınca sistemin
                        // kendi tıklaması tek silmeyi yapar.
                        false
                    }
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        repeater?.let(handler::removeCallbacks)
                        repeater = null
                        // Tekrar çalıştıysa parmak kalkışını YUTARIZ: aksi
                        // hâlde sistem tıklaması bir fazla silerdi.
                        repeated
                    }
                    else -> false
                }
            }
        }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(color(R.color.ime_text))
            setBackgroundColor(color(R.color.ime_surface))
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(3), 0, dp(3)) }
            setOnClickListener { onClick() }
        }

    /**
     * Kilit açma ekranı ayrı bir aktivitede açılır; onaylandıktan sonra
     * kullanıcı yazdığı uygulamaya döner ve klavye tazelenir ([onWindowShown]).
     */
    private fun startUnlock() {
        startActivity(Intent(this, ImeUnlockActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    private fun switchBackToKeyboard() {
        if (Build.VERSION.SDK_INT >= 28) {
            switchToPreviousInputMethod()
        } else {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .showInputMethodPicker()
        }
    }
}
