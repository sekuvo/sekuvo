package com.afgover.vault.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.afgover.vault.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.afgover.vault.core.AppLocale

/**
 * Telefonu bilgisayara Bluetooth klavye (HID cihazı) olarak tanıtır ve
 * verilen metni tuş basımları halinde gönderir.
 *
 * Metin ağdan veya panodan geçmez; Bluetooth bağlantısının kendi şifrelemesi
 * içinde tuş tuş iletilir. Bilgisayara hiçbir yazılım kurulması gerekmez.
 *
 * İzinler çağıran taraf (BtTypeDialog) tarafından garanti edilir; yine de tüm
 * BT çağrıları SecurityException'a karşı korunur.
 */
@SuppressLint("MissingPermission")
object BtHidManager {

    sealed interface State {
        data object Idle : State
        data object Unsupported : State
        data object Registering : State
        /**
         * Kayıt [KAYIT_ZAMAN_ASIMI_MS] içinde tamamlanmadı: telefonun
         * Bluetooth'u klavye rolünü açamıyor. Ölçüldü (23 Ara 2026, One UI 9):
         * telefonun HID host tarafı kapalı kaldı (`BTIF_HH_DISABLED`), her
         * kayıt cevapsız bekledi ve ekran sonsuza dek "hazırlanıyor" gösterdi;
         * telefonu yeniden başlatmak düzeltti. Öncesinde Bluetooth kapatılıp
         * açılmıştı; tetikleyicinin bu olduğu bir çıkarım. Kullanıcıya çözüm
         * yolu söylenir, "Tekrar dene" kaydı baştan alır.
         */
        data object Stuck : State
        /** HID uygulaması kayıtlı; cihaz seçilebilir. */
        data object Ready : State
        data class Connecting(val name: String) : State
        data class Connected(val name: String) : State
    }

    /**
     * Kullanıcının seçmediği bir bilgisayar klavye olarak bağlanmak istedi.
     * Bağlantısı hemen kesilir (sır ona gitmesin); kullanıcı "evet" derse
     * telefon ona kendisi bağlanır.
     */
    data class Teklif(val name: String)

    /** Başarılı kayıt 0,1 sn'nin altında tamamlanıyor (ölçüldü, 23 Ara 2026); bu kadar beklenir. */
    private const val KAYIT_ZAMAN_ASIMI_MS = 6_000L

    /**
     * Bağlanma bu sürede tamamlanmazsa bırakılır. 21 Ara 2026'da kabul
     * etmeyen bir Windows'a bağlanma ~17 sn "bağlanıyor"da kalıp kendiliğinden
     * düştü (ölçüldü); bekçi ondan sonra gelir, düşme olursa önce o yakalanır.
     */
    private const val BAGLANMA_ZAMAN_ASIMI_MS = 20_000L

    /**
     * Bluetooth açıldıktan sonra kayıt için beklenen süre. Kayıt açıkken
     * Bluetooth kapatılıp açıldıktan sonra (23 Ara 2026) telefonun klavye
     * kaydı bir daha tamamlanmadı, yeniden başlatmak düzeltti. Eski kod,
     * Bluetooth açılır açılmaz profil bağlantısı geri gelince hemen
     * kaydoluyordu; takılmanın bu acele olduğu bir çıkarım. Kısa bir bekleme
     * ucuz bir önlem.
     */
    private const val BT_ACILIS_BEKLEMESI_MS = 1_500L

    /**
     * Tuş gönderim temposu: her rapordan sonra beklenen süre. Karakter başına
     * iki rapor gider (basma + bırakma), yani maliyet [stepMs] x 2.
     *
     * Bu değerler bağlantının fiziksel sınırı değil, seçilmiş bir emniyet
     * payıdır — hangisinin çalıştığı bilgisayara ve ortama göre değişir,
     * "Hız testi" ile ölçülür.
     */
    enum class Speed(@StringRes val labelRes: Int, val stepMs: Long) {
        SAFE(R.string.bt_speed_safe, 12),
        FAST(R.string.bt_speed_fast, 5),
        TURBO(R.string.bt_speed_turbo, 2);

        /** Karakter başına yaklaşık maliyet (ms). */
        val perCharMs: Long get() = stepMs * 2
    }

    /**
     * Yazma sonucu. [cancelled] ya da [aborted] ise bilgisayardaki metin
     * EKSİKTİR; [untyped] doluysa aradan karakter atlanmıştır.
     */
    data class TypeResult(
        val typed: Int,
        val untyped: List<Char>,
        val elapsedMs: Long,
        val cancelled: Boolean = false,
        val aborted: Boolean = false
    ) {
        val complete: Boolean get() = !cancelled && !aborted && untyped.isEmpty()

        /** Ölçülen gerçek hız (karakter/sn). */
        val charsPerSecond: Int
            get() = if (elapsedMs <= 0L) 0 else (typed * 1000L / elapsedMs).toInt()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    /**
     * Hata, METİN değil kaynak kimliği olarak yayınlanır: bu nesne bir
     * `object` ve elinde Context yok, dolayısıyla dile göre metin üretemez.
     * Çeviriyi arayüz yapar (yerelleştirme).
     */
    data class BtError(@StringRes val res: Int, val args: List<Any> = emptyList())

    private val _lastError = MutableStateFlow<BtError?>(null)
    val lastError: StateFlow<BtError?> = _lastError

    private val _teklif = MutableStateFlow<Teklif?>(null)
    val teklif: StateFlow<Teklif?> = _teklif

    /**
     * Bluetooth her açıldığında artar. Ekranlar bunu izleyip kaydı yeniden
     * alır: kayıt, Bluetooth kapanırken bırakılır (bkz. [btDurumunuDinle]).
     */
    private val _btAcilis = MutableStateFlow(0)
    val btAcilis: StateFlow<Int> = _btAcilis

    private var hid: BluetoothHidDevice? = null
    private var connectedDevice: BluetoothDevice? = null
    /**
     * Kullanıcının bu oturumda 'Bağlan' dediği cihaz; yalnız buna yazılır.
     * [stop] onu siler. Silinmiyordu: 23 Ara 2026'da önceki oturumda seçilen
     * Mac beklenen cihaz olarak kaldı ve sihirbazda yeni eşleşen Windows'un
     * kendi açtığı klavye bağlantısı 21 ms içinde kesildi (B-183).
     */
    private var intendedDevice: BluetoothDevice? = null
    private var adapter: BluetoothAdapter? = null
    /** Bağlanma isteği giden ya da bağlanması kabul edilen, cevabı beklenen cihaz (bekçi için). */
    private var baglanilan: BluetoothDevice? = null
    /** Teklif edilen (bağlantısı kesilmiş, kullanıcıya sorulan) cihaz. */
    private var teklifCihazi: BluetoothDevice? = null
    /** Kullanıcının bu oturumda "hayır" dediği cihazlar: bir daha sorulmaz, sessizce kesilir. */
    private val reddedilenler = mutableSetOf<String>()
    /**
     * Bağlantısını Sekuvo'nun kestiği, kopma bildirimi henüz gelmemiş
     * cihazlar. O bildirim yeni bir bağlanma denemesinin cevabı sanılmasın.
     */
    private val kesiliyor = mutableSetOf<String>()

    /**
     * Kurulum sihirbazı açık mı? Sihirbazda seçim yokken bağlanan bilgisayar
     * sorulmadan kabul edilir: yeni eşleşen bilgisayar klavye bağlantısını
     * çoğu zaman kendisi başlatır, sihirbaz yalnız deneme yazısı yazar ve
     * bilgisayarın adını gösterir. Seçilen ya da yeni eşleşen bir bilgisayar
     * varken gelen başkası sessizce kesilir. 💻 ekranında ise seçilmeyen her
     * bilgisayar için kullanıcıya sorulur ([teklif]). [stop] kapatır.
     */
    var sihirbazAcik: Boolean = false

    private var btAlicisi: BroadcastReceiver? = null
    /** Alıcının kaydedildiği bağlam: hep applicationContext, uygulama yaşadıkça yaşar; sızıntı değil. */
    @SuppressLint("StaticFieldLeak")
    private var btAliciBaglami: Context? = null
    /** Bluetooth'un son açıldığı an ([SystemClock.elapsedRealtime]); hiç görülmediyse 0. */
    private var btAcildiAn = 0L
    /** Bluetooth yeni açıldığı için ertelenmiş kayıt. */
    private var bekleyenKayit: Runnable? = null
    /**
     * Her bırakışta artar. Bırakılmış bir kaydın ya da profil bağlantısının
     * geç gelen geri çağrısı yeni oturumu bozmasın diye geri çağrılar kendi
     * neslini taşır.
     */
    private var kayitNesli = 0

    // Testler BtHidManager'a dokunmaz; yine de Looper'a ancak ilk kullanımda git.
    private val zamanlayici by lazy { Handler(Looper.getMainLooper()) }

    private val kayitBekcisi = Runnable {
        if (_state.value == State.Registering) {
            _state.value = State.Stuck
            _lastError.value = BtError(R.string.bt_err_register_stuck)
        }
    }

    private val baglanmaBekcisi = Runnable {
        val cihaz = baglanilan ?: return@Runnable
        baglanilan = null
        if (_state.value is State.Connecting) {
            kes(cihaz)
            _state.value = State.Ready
            _lastError.value = BtError(R.string.bt_err_connect_refused, listOf(deviceName(cihaz)))
        }
    }

    /** Standart 8 baytlık boot klavye rapor tanımı. */
    private val KEYBOARD_DESCRIPTOR = byteArrayOf(
        0x05.toByte(), 0x01, // Usage Page (Generic Desktop)
        0x09.toByte(), 0x06, // Usage (Keyboard)
        0xA1.toByte(), 0x01, // Collection (Application)
        0x05.toByte(), 0x07, //   Usage Page (Key Codes)
        0x19.toByte(), 0xE0.toByte(), //   Usage Min (224)
        0x29.toByte(), 0xE7.toByte(), //   Usage Max (231)
        0x15.toByte(), 0x00, //   Logical Min (0)
        0x25.toByte(), 0x01, //   Logical Max (1)
        0x75.toByte(), 0x01, //   Report Size (1)
        0x95.toByte(), 0x08, //   Report Count (8)
        0x81.toByte(), 0x02, //   Input (Data, Var, Abs) — değiştirici tuşlar
        0x95.toByte(), 0x01, //   Report Count (1)
        0x75.toByte(), 0x08, //   Report Size (8)
        0x81.toByte(), 0x01, //   Input (Const) — ayrılmış bayt
        0x95.toByte(), 0x06, //   Report Count (6)
        0x75.toByte(), 0x08, //   Report Size (8)
        0x15.toByte(), 0x00, //   Logical Min (0)
        0x25.toByte(), 0x65, //   Logical Max (101)
        0x05.toByte(), 0x07, //   Usage Page (Key Codes)
        0x19.toByte(), 0x00, //   Usage Min (0)
        0x29.toByte(), 0x65, //   Usage Max (101)
        0x81.toByte(), 0x00, //   Input (Data, Array) — 6 tuş
        0xC0.toByte()        // End Collection
    )

    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= 28

    /**
     * Telefonu klavye olarak kaydeder. Takılı kalmış bir kayıttan
     * ([State.Stuck]) çağrılırsa ("Tekrar dene") kayıt ve profil bağlantısı
     * önce bırakılır, sonra baştan alınır. Bluetooth az önce açıldıysa kayıt
     * [BT_ACILIS_BEKLEMESI_MS] dolana dek ertelenir; ekran bu sürede
     * "hazırlanıyor" gösterir.
     */
    @RequiresApi(28)
    fun start(context: Context) {
        val simdi = _state.value
        if (simdi != State.Idle && simdi != State.Unsupported && simdi != State.Stuck) return
        val uygulama = context.applicationContext
        if (simdi == State.Stuck) birak()
        _lastError.value = null
        btDurumunuDinle(uygulama)
        val manager = uygulama.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val btAdapter = manager.adapter
        if (btAdapter == null || safe { btAdapter.isEnabled } != true) {
            _state.value = State.Idle
            _lastError.value = BtError(R.string.bt_err_off)
            return
        }
        adapter = btAdapter
        _state.value = State.Registering
        val bekle = btAcildiAn + BT_ACILIS_BEKLEMESI_MS - SystemClock.elapsedRealtime()
        if (btAcildiAn != 0L && bekle > 0) {
            val ertelenen = Runnable {
                bekleyenKayit = null
                if (_state.value == State.Registering) kaydol(uygulama, btAdapter)
            }
            bekleyenKayit = ertelenen
            zamanlayici.postDelayed(ertelenen, bekle)
        } else {
            kaydol(uygulama, btAdapter)
        }
    }

    /** "Tekrar dene": takılı kaydı bırakıp baştan alır (API 28 altında bir şey yapmaz). */
    fun tekrarDene(context: Context) {
        if (Build.VERSION.SDK_INT >= 28) start(context)
    }

    @RequiresApi(28)
    private fun kaydol(context: Context, btAdapter: BluetoothAdapter) {
        zamanlayici.removeCallbacks(kayitBekcisi)
        zamanlayici.postDelayed(kayitBekcisi, KAYIT_ZAMAN_ASIMI_MS)

        // Profil bağlantısı duruyor ama kayıt düşmüşse (sistem, uygulama ön
        // plandan çıkınca HID kaydını kendiliğinden siler — ölçüldü) yalnız
        // yeniden kaydol; yeni bir profil bağlantısı açmaya gerek yok.
        hid?.let { mevcut ->
            registerApp(context, mevcut)
            return
        }

        val nesil = ++kayitNesli
        val ok = safe {
            btAdapter.getProfileProxy(
                context,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        if (profile != BluetoothProfile.HID_DEVICE) return
                        // Bırakılmış bir oturumun (stop, Bluetooth kapandı, "Tekrar
                        // dene") geç gelen ya da Bluetooth açılınca kendiliğinden
                        // yeniden kurulan bağlantısıyla kaydolma.
                        if (nesil != kayitNesli || hid != null || _state.value != State.Registering) {
                            safe { btAdapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy) }
                            return
                        }
                        val hidDevice = proxy as BluetoothHidDevice
                        hid = hidDevice
                        registerApp(context, hidDevice)
                    }

                    override fun onServiceDisconnected(profile: Int) {
                        if (profile != BluetoothProfile.HID_DEVICE || nesil != kayitNesli) return
                        // Bluetooth hizmeti gitti: bu profil bağlantısı bir daha
                        // kullanılmaz; ekran öndeyse kayıt baştan alınır.
                        birak()
                        _state.value = State.Idle
                    }
                },
                BluetoothProfile.HID_DEVICE
            )
        }
        if (ok != true) {
            zamanlayici.removeCallbacks(kayitBekcisi)
            _state.value = State.Unsupported
            _lastError.value = BtError(R.string.bt_err_unsupported)
        }
    }

    /**
     * Bluetooth kapanırken kaydı bırakır; açılınca [btAcilis]'ı artırır ve
     * açılış anını kaydeder (kayıt o andan [BT_ACILIS_BEKLEMESI_MS] sonra).
     * Yeniden kayıt, ekran öndeyken yapılır ([btAcilis]'ı izleyen ekranlar).
     *
     * Eylem korumalı bir sistem yayınıdır, başka bir uygulama gönderemez.
     * Alıcı yine de dışa açık kaydedilir: Bluetooth yayınlarını ayrı bir
     * uid'deki Bluetooth uygulaması gönderiyor ve 23 Ara 2026'da sihirbazın
     * dışa kapalı alıcısı eşleşme yayınını alanlar arasında yoktu (ölçüldü;
     * sebebin dışa kapalılık olduğu bir çıkarım, B-183).
     */
    private fun btDurumunuDinle(context: Context) {
        if (btAlicisi != null) return
        val alici = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                        if (_state.value != State.Idle || hid != null) {
                            birak()
                            _state.value = State.Idle
                        }
                        _lastError.value = BtError(R.string.bt_err_off)
                    }
                    BluetoothAdapter.STATE_ON -> {
                        btAcildiAn = SystemClock.elapsedRealtime()
                        if (_lastError.value?.res == R.string.bt_err_off) _lastError.value = null
                        _btAcilis.value++
                    }
                }
            }
        }
        safe {
            ContextCompat.registerReceiver(
                context, alici, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
            btAlicisi = alici
            btAliciBaglami = context
        }
    }

    @RequiresApi(28)
    private fun registerApp(context: Context, hidDevice: BluetoothHidDevice) {
        // Bu ad ve açıklama KARŞI BİLGİSAYARDA görünür (eşleşme listesinde),
        // yani telefonun dilinde olmalı — Context burada var (yerelleştirme).
        // Buraya applicationContext geliyor ve o uygulama diline sarılmamıştır
        // (denetim): karşı bilgisayarda ad yanlış dilde görünürdü.
        val yerel = AppLocale.wrap(context)
        val sdp = BluetoothHidDeviceAppSdpSettings(
            yerel.getString(R.string.bt_sdp_name),
            yerel.getString(R.string.bt_sdp_description),
            "Sekuvo",
            BluetoothHidDevice.SUBCLASS1_KEYBOARD,
            KEYBOARD_DESCRIPTOR
        )
        val nesil = kayitNesli
        val ok = safe {
            hidDevice.registerApp(
                sdp, null, null, context.mainExecutor,
                object : BluetoothHidDevice.Callback() {
                    override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                        if (nesil != kayitNesli) return   // bırakılmış kaydın geç gelen haberi
                        val simdi = _state.value
                        if (registered) {
                            zamanlayici.removeCallbacks(kayitBekcisi)
                            // Bekçiden sonra geç gelen kayıt da geçerli.
                            if (simdi == State.Registering || simdi == State.Stuck) {
                                _state.value = State.Ready
                                if (_lastError.value?.res == R.string.bt_err_register_stuck) _lastError.value = null
                            }
                        } else if (simdi != State.Registering && simdi != State.Stuck) {
                            // Kayıt düştü: Sekuvo arka plana geçti ya da başka
                            // bir uygulama kaydı aldı. Ekran öndeyse yeniden
                            // kaydolur (HidKaydiniCanliTut). Kayıt sürerken gelen
                            // "kayıtsız" bekçinin kararına bırakılır; takılı
                            // kayıtta ekran "Tekrar dene"de kalır (kendiliğinden
                            // yeniden deneme döngüsü olmasın).
                            zamanlayici.removeCallbacks(baglanmaBekcisi)
                            connectedDevice = null
                            baglanilan = null
                            kesiliyor.clear()
                            teklifiTemizle()
                            _state.value = State.Idle
                        }
                    }

                    override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
                        if (nesil != kayitNesli) return
                        val adres = deviceAddress(device)
                        when (state) {
                            BluetoothProfile.STATE_CONNECTED -> when (karar(device)) {
                                GelenBaglanti.KABUL -> {
                                    zamanlayici.removeCallbacks(baglanmaBekcisi)
                                    baglanilan = null
                                    kesiliyor.remove(adres)
                                    teklifiTemizle()
                                    connectedDevice = device
                                    _state.value = State.Connected(deviceName(device))
                                    _lastError.value = null
                                }
                                // Kullanıcının seçmediği bilgisayar: sır ona gitmesin
                                // diye bağlantı hemen kesilir (denetim), ama artık
                                // sessizce değil, kullanıcıya sorulur (B-156, B-182).
                                GelenBaglanti.SOR -> {
                                    kes(device)
                                    teklifCihazi = device
                                    _teklif.value = Teklif(deviceName(device))
                                }
                                GelenBaglanti.KES -> kes(device)
                            }
                            BluetoothProfile.STATE_CONNECTING ->
                                // Bilgisayarın kendi başlattığı, kabul edilecek bağlantı.
                                if (_state.value == State.Ready && karar(device) == GelenBaglanti.KABUL) {
                                    _state.value = State.Connecting(deviceName(device))
                                    bekciyiKur(device)
                                }
                            BluetoothProfile.STATE_DISCONNECTING ->
                                if (adres !in kesiliyor) koptu(device)
                            BluetoothProfile.STATE_DISCONNECTED ->
                                if (!kesiliyor.remove(adres)) koptu(device)
                        }
                    }
                }
            )
        }
        if (ok != true) {
            zamanlayici.removeCallbacks(kayitBekcisi)
            _state.value = State.Unsupported
            _lastError.value = BtError(R.string.bt_err_register)
        }
    }

    /** Gelen bağlantı için karar (saf kural: [gelenBaglanti]). */
    private fun karar(device: BluetoothDevice): GelenBaglanti {
        val bagli = connectedDevice
        return gelenBaglanti(
            gelen = deviceAddress(device),
            secilen = intendedDevice?.let(::deviceAddress),
            sihirbaz = sihirbazAcik,
            bagliBaskasi = bagli != null && bagli != device,
            reddedilenler = reddedilenler
        )
    }

    /** Bağlantıyı Sekuvo keser; kopma bildirimi gelince yeni bir denemeye karıştırılmaz. */
    private fun kes(device: BluetoothDevice) {
        if (Build.VERSION.SDK_INT >= 28) {
            val adres = deviceAddress(device)
            if (adres.isNotEmpty()) kesiliyor.add(adres)
            if (safe { hid?.disconnect(device) } != true) kesiliyor.remove(adres)
        }
    }

    private fun koptu(device: BluetoothDevice) {
        if (connectedDevice == device) {
            connectedDevice = null
            if (_state.value is State.Connected) _state.value = State.Ready
        } else if (baglanilan == device && _state.value is State.Connecting) {
            // Bağlanırken düştü: bilgisayar kabul etmedi. 21 Ara 2026'da
            // Windows'a iki deneme böyle ~17 sn sonra düştü, ekranda yalnız
            // "bağlanıyor" vardı, sonra hiçbir açıklama yoktu.
            zamanlayici.removeCallbacks(baglanmaBekcisi)
            baglanilan = null
            _state.value = State.Ready
            _lastError.value = BtError(R.string.bt_err_connect_refused, listOf(deviceName(device)))
        }
    }

    private fun bekciyiKur(device: BluetoothDevice) {
        baglanilan = device
        zamanlayici.removeCallbacks(baglanmaBekcisi)
        zamanlayici.postDelayed(baglanmaBekcisi, BAGLANMA_ZAMAN_ASIMI_MS)
    }

    private fun teklifiTemizle() {
        teklifCihazi = null
        _teklif.value = null
    }

    /** Kullanıcı teklif edilen bilgisayara "bağlan" dedi: artık seçilen o. */
    fun teklifiKabulEt() {
        val cihaz = teklifCihazi
        teklifiTemizle()
        if (cihaz != null && Build.VERSION.SDK_INT >= 28) connect(cihaz)
    }

    /** Kullanıcı "bu değil" dedi: bu oturumda o bilgisayar bir daha sorulmaz. */
    fun teklifiReddet() {
        teklifCihazi?.let { deviceAddress(it).takeIf(String::isNotEmpty)?.let(reddedilenler::add) }
        teklifiTemizle()
    }

    /** Eşleştirilmiş cihazlar (bilgisayarını buradan seçersin). */
    fun bondedDevices(): List<Pair<String, BluetoothDevice>> =
        safe {
            adapter?.bondedDevices?.map { deviceName(it) to it }?.sortedBy { it.first }
        } ?: emptyList()

    /** Cihazın türü (ikon ve bilgisayar süzgeci için); okunamazsa [BtCihazTuru.DIGER]. */
    fun deviceType(device: BluetoothDevice): BtCihazTuru =
        safe { BtCihazTuru.sinifindan(device.bluetoothClass) } ?: BtCihazTuru.DIGER

    /** Cihazın kalıcı kimliği (yıldız ve son kullanılan kaydı için). */
    fun deviceAddress(device: BluetoothDevice): String = safe { device.address }.orEmpty()

    /**
     * Kurulum sihirbazı: kullanıcının az önce eşleştirdiği bilgisayarı
     * beklenen cihaz yapar. Bilgisayar klavye bağlantısını kendisi başlatırsa
     * (Windows çoğu zaman böyle yapar) reddedilmez; başka bir cihazın
     * kendiliğinden gelen bağlantısı ise kesilir. null: beklenen cihaz yok
     * (sihirbazda yeni eşleştirmeye geçildi).
     */
    fun expect(device: BluetoothDevice?) {
        intendedDevice = device
    }

    /** Eşleşme tamam mı? Yarım kalan (BONDING) eşleşme listede yine görünür. */
    fun eslesmeTamam(device: BluetoothDevice): Boolean =
        safe { device.bondState } == BluetoothDevice.BOND_BONDED

    /** Bağlı bilgisayarın adresi (son kullanılan kaydı için); bağlı değilse null. */
    fun connectedAddress(): String? = connectedDevice?.let { safe { it.address } }

    /** Ekranda gösterilecek cihaz adı (kurulum sihirbazındaki eşleşme bildirimi için). */
    fun displayName(device: BluetoothDevice): String = deviceName(device)

    /** Telefonun Bluetooth adı: bilgisayarın listesinde aranacak ad budur. */
    fun phoneName(context: Context): String? = safe {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.name
    }

    fun isBluetoothOn(context: Context): Boolean = safe {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled
    } == true

    @RequiresApi(28)
    fun connect(device: BluetoothDevice) {
        _lastError.value = null
        teklifiTemizle()
        intendedDevice = device
        reddedilenler.remove(deviceAddress(device))
        val hidDevice = hid
        if (hidDevice == null) {
            _lastError.value = BtError(R.string.bt_err_connect)
            return
        }
        // Yarım kalmış eşleşmede Samsung bağlanmayı reddediyor ("Bondstate is
        // BONDING. Don't try connect()", 21 ve 23 Ara 2026) ve kullanıcı yalnız
        // genel "bağlanılamadı" görüyordu. Sebebi ve çözümü söyle (B-182).
        if (safe { device.bondState } == BluetoothDevice.BOND_BONDING) {
            _lastError.value = BtError(R.string.bt_err_bonding, listOf(deviceName(device)))
            return
        }
        _state.value = State.Connecting(deviceName(device))
        bekciyiKur(device)
        val ok = safe { hidDevice.connect(device) }
        if (ok != true) {
            zamanlayici.removeCallbacks(baglanmaBekcisi)
            baglanilan = null
            _state.value = State.Ready
            _lastError.value = BtError(R.string.bt_err_connect)
        }
    }

    /**
     * Raporu gönderir; kuyruk doluysa katlanarak geri çekilip tekrar dener.
     * Toplam bekleme 2+4+8+16+32+64 = 126 ms — bilgisayarların en kısa tuş
     * tekrarı gecikmesinin (~250 ms) altında kalır, yani basılı tuş bu
     * denemeler sırasında kendi kendine tekrarlamaz.
     */
    @RequiresApi(28)
    private fun sendReport(
        hidDevice: BluetoothHidDevice,
        device: BluetoothDevice,
        report: ByteArray
    ): Boolean {
        var bekleme = 2L
        repeat(6) {
            if (safe { hidDevice.sendReport(device, 0, report) } == true) return true
            Thread.sleep(bekleme)
            bekleme *= 2
        }
        return false
    }

    /**
     * Metni tuş basımları olarak gönderir. Arka plan iş parçacığında çağrılmalı.
     *
     * Her karakter iki rapordur ve her rapordan sonra [speed] kadar beklenir.
     * Tempo bağlantının taşıyabileceğinden hızlıysa gönderim kuyruğu dolar:
     * o durumda [sendReport] geri çekilip tekrar dener, yine olmuyorsa yazma
     * DURUR ve [TypeResult.aborted] ile bildirilir. Eskiden `sendReport`'un
     * dönüşü yutuluyordu — başarısız rapor sessizce kaybolur, 5.000 karakterlik
     * bir sırda eksik karakter fark edilmezdi.
     *
     * @param onProgress yazılan karakter sayısı (her karakterde değil, ~25'te bir)
     * @param isCancelled true dönerse yazma bırakılır (tuş basılı bırakılmaz)
     */
    @RequiresApi(28)
    fun typeText(
        text: String,
        layout: HidLayouts.Layout,
        speed: Speed = Speed.FAST,
        onProgress: (Int) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): TypeResult {
        val hidDevice = hid
        val device = connectedDevice
        if (hidDevice == null || device == null) {
            _lastError.value = BtError(R.string.bt_err_no_link)
            return TypeResult(0, text.toList(), 0L, aborted = true)
        }
        _lastError.value = null   // önceki denemenin hatası ekranda kalmasın
        val map = HidLayouts.map(layout)
        val untyped = mutableListOf<Char>()
        val release = ByteArray(8)
        val basladi = SystemClock.elapsedRealtime()
        var typed = 0

        fun gecen() = SystemClock.elapsedRealtime() - basladi

        fun birak() {
            // Hangi yoldan çıkarsak çıkalım tuş basılı kalmamalı: kalırsa
            // bilgisayar tuş tekrarına girer ve metne çöp karakter ekler.
            // Abort'un sebebi zaten kuyruğun dolu olmasıdır; tek deneme yetmez,
            // geri çekilmeli gönderim kullan ve son çare bağlantıyı kopar (denetim).
            if (!sendReport(hidDevice, device, release)) {
                safe { hidDevice.disconnect(device) }
            }
        }

        for ((i, ch) in text.withIndex()) {
            if (isCancelled()) {
                birak()
                return TypeResult(typed, untyped, gecen(), cancelled = true)
            }
            val stroke = map[ch]
            if (stroke == null) {
                untyped.add(ch)
                continue
            }
            val press = byteArrayOf(
                stroke.modifier.toByte(), 0,
                stroke.usage.toByte(), 0, 0, 0, 0, 0
            )
            if (!sendReport(hidDevice, device, press)) {
                birak()
                _lastError.value = BtError(R.string.bt_err_queue, listOf(typed))
                return TypeResult(typed, untyped, gecen(), aborted = true)
            }
            Thread.sleep(speed.stepMs)
            if (!sendReport(hidDevice, device, release)) {
                birak()
                _lastError.value = BtError(R.string.bt_err_queue, listOf(typed))
                return TypeResult(typed, untyped, gecen(), aborted = true)
            }
            Thread.sleep(speed.stepMs)
            typed++
            if (i % 25 == 0) onProgress(typed)
        }
        onProgress(typed)
        return TypeResult(typed, untyped, gecen())
    }

    /**
     * Kaydı ve profil bağlantısını bırakır; bekçileri, bekleyen kaydı ve
     * teklifi siler. Bu oturumun bütün geç gelen geri çağrıları artık yok
     * sayılır ([kayitNesli]). Durumu değiştirmez: çağıran belirler.
     */
    private fun birak() {
        zamanlayici.removeCallbacks(kayitBekcisi)
        zamanlayici.removeCallbacks(baglanmaBekcisi)
        bekleyenKayit?.let(zamanlayici::removeCallbacks)
        bekleyenKayit = null
        kayitNesli++
        val eski = hid
        if (eski != null && Build.VERSION.SDK_INT >= 28) {
            // Ayrı ayrı: biri hata verirse öbürü yine denensin.
            safe { eski.unregisterApp() }
            safe { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, eski) }
        }
        hid = null
        connectedDevice = null
        baglanilan = null
        kesiliyor.clear()
        teklifiTemizle()
    }

    /** Ekran kapandı: her şeyi bırak; sonraki ekran temiz başlar. */
    fun stop() {
        birak()
        val alici = btAlicisi
        if (alici != null) safe { btAliciBaglami?.unregisterReceiver(alici) }
        btAlicisi = null
        btAliciBaglami = null
        intendedDevice = null
        sihirbazAcik = false
        reddedilenler.clear()
        _state.value = State.Idle
    }

    private fun deviceName(device: BluetoothDevice): String =
        safe { device.name } ?: device.address ?: "Bilinmeyen cihaz"

    /** BT çağrılarını izin/durum hatalarına karşı sarar. */
    private fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (e: SecurityException) {
            null
        } catch (e: Exception) {
            null
        }
}
