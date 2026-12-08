# SOXLB Takip

Binance'teki **SOXLB/USDT** (spot) fiyatının emir defterinden ve **BTC** fiyatından ne kadar ve ne kadar gecikmeyle etkilendiğini ölçen, tablette 7/24 çalışan Android uygulaması. Veriler tablette saklanır; dashboard'a telefondan Tailscale ile erişilir.

> Yalnızca analiz aracıdır: emir vermez, API anahtarı kullanmaz (Binance'in herkese açık verisi).

## Kurulum (adım adım)

### 1. APK'yı indirin
1. Tablette tarayıcıyla bu deponun **Releases** sayfasını açın (sağ taraftaki "Releases" bağlantısı).
2. En üstteki (Latest) sürümde `soxltakip-v1.0.X.apk` dosyasına dokunup indirin.

### 2. Kurun
1. İndirilen dosyayı açın.
2. "Bilinmeyen kaynaklardan yükleme" izni sorulursa tarayıcıya izin verin ve **Yükle**'ye dokunun.
3. Yeni sürümler aynı şekilde eskisinin üzerine kurulur; kayıtlı veriler silinmez.

### 3. İlk açılış izinleri (uygulama sizi adım adım yönlendirir)
1. **Dashboard şifresi** belirleyin (en az 6 karakter). Telefondan girişte bu şifre sorulur.
2. **Bildirim izni** → İzin ver (kalıcı "Kayıt yapılıyor" bildirimi için).
3. **Pil optimizasyonu** → "Pil optimizasyonunu kapat" → **İzin ver**.

### 4. MagicOS pil ayarı (önemli — yapılmazsa sistem uygulamayı kapatır)
1. **Ayarlar → Pil → Uygulama başlatma** (uygulamadaki "Uygulama başlatma ayarlarını aç" düğmesi doğrudan açmayı dener).
2. **SOXLB Takip**'in anahtarını kapatın → **Manuel yönet**.
3. Açılan pencerede **Otomatik başlatma**, **İkincil başlatma** ve **Arka planda çalıştır** seçeneklerinin üçünü de açık bırakıp **Tamam**'a dokunun.
4. Önerilir: Son uygulamalar ekranında uygulama kartını aşağı kaydırıp **kilitleyin**; tableti şarjda tutun.
5. Aynı ayarları **Tailscale** uygulaması için de yapın.

### 4b. Tailscale'in ekran kapalıyken kopmaması
1. **Ayarlar → Diğer bağlantılar → VPN** → Tailscale'in yanındaki ⚙ → **Her zaman açık VPN**'i açın (kurulum ekranındaki "VPN ayarlarını aç" düğmesi buraya götürür).
2. Tailscale için pil optimizasyonunu kapatın ve **Uygulama başlatma → Manuel yönet** yapın.
3. login.tailscale.com → Machines → tabletin menüsü → **Disable key expiry** (yoksa birkaç ayda bir oturum düşer).

Tailscale koparsa kayıt **durmaz**, sadece telefondan erişilemez. Uygulama bunu fark edip bildirimde "Tailscale KAPALI" yazar ve Tailscale'e otomatik yeniden bağlanma isteği gönderir.

Sonra **"Bitti — kaydı başlat"**'a dokunun. Ana ekranda durum, disk kullanımı, tabletin Tailscale IP'si ve dashboard adresi görünür. Tablet yeniden başlarsa kayıt kendiliğinden başlar.

### 5. Telefondan dashboard
1. Tablete ve telefona **Tailscale** uygulamasını kurun, aynı hesapla giriş yapın, ikisinde de bağlanın.
2. Telefonun tarayıcısında açın: **`http://<tablet-tailscale-adı>:8000`**
   (ör. `http://honor-pad-9:8000` veya ana ekranda yazan `http://100.x.y.z:8000`).
3. Belirlediğiniz şifreyle giriş yapın.

## Dashboard'da neler var
- **Durum çubuğu:** bağlantı, son veri zamanı, senkron hataları, bugünkü boşluklar, disk, pil/şarj.
- **Gün/saat seçici** ve **Canlı** mod (her saniye güncellenir).
- **Grafikler:** SOXLB ve BTC fiyatı (% değişim veya iki eksenli fiyat), imbalance ve ±%0.5/1/2 bant dengesi ile fiyat değişimi, saniyelik alış/satış hacmi, emir defteri ısı haritası (duvarlar parlak çizgi olarak görünür), duvar olayları ve büyük işlemler listesi.
- **Analiz paneli** (sunucuda hesaplanır, önbelleklenir): 1 sn/10 sn/1 dk/5 dk korelasyon ve beta, gecikme profili, BTC'nin büyük hareketlerinden sonra SOXLB tepkisi, imbalance'ın sonraki 5/30/60 sn fiyatı açıklama gücü (korelasyon + R²), duvar olaylarından sonra ortalama fiyat hareketi ve sade Türkçe özet.
- **CSV indirme:** saniyelik özet, ham işlemler, duvar olayları, 1 dk mumlar.

## Nasıl çalışır (kısaca)
- Binance WebSocket: SOXLBUSDT `depth@100ms`, `aggTrade`, `kline_1s`, `kline_1m`; BTCUSDT `aggTrade`, `kline_1s`, `kline_1m`.
- **Tam emir defteri:** resmi "local order book" yöntemi (REST snapshot + diff akışı, `lastUpdateId`/`U`/`u` kontrolü). Sıra bozulursa otomatik yeniden senkron yapılır ve günlüğe yazılır.
- **Her saniye** kaydedilir: ±%2 bant içindeki (her tarafta en az 100) seviye, en iyi alış/satış, spread, toplam hacimler, imbalance, bant hacimleri, o saniyenin alış/satış hacmi, işlem sayısı, en büyük işlem, BTC fiyatı ve hacmi. Ham aggTrade'ler tek tek saklanır.
- **Emir duvarları:** banttaki medyan seviyenin 5 katı (ve en az 5.000 USDT) emirler takip edilir; belirdi/büyüdü/küçüldü/kayboldu olayları, o fiyattaki işlemlerle karşılaştırılarak **yendi / kısmen yendi / çekildi** diye etiketlenir.
- **Boşluk doldurma:** bağlantı kesilir veya servis yeniden başlarsa kaçan işlemler REST'ten (`aggTrades fromId`) ve saniyelik fiyatlar 1 sn mumlardan tamamlanır; o aralıkta emir defteri "veri yok" olarak işaretlenir. İlk açılışta son 30 günün 1 dk mumları çekilir.
- **Depolama:** SQLite (WAL, toplu yazma). Ham seviye snapshot'ları her gece gzip'li dosyalara arşivlenir, 30 günden eskisi silinir; disk %85'i geçerse en eski arşiv silinir. Özet tablolar ve olaylar kalıcıdır.
- Ayarlar ekranından semboller, bant, seviye sayısı, duvar eşiği, saklama süresi ve port değiştirilebilir.

## Geliştirme
- Her push'ta GitHub Actions birim testleri çalıştırır, APK'yı derler ve **Releases**'a yükler (`.github/workflows/build.yml`). APK, depodaki sabit debug anahtarıyla imzalanır; böylece güncellemeler üst üste kurulabilir.
- Yerelde: `./gradlew :app:testDebugUnitTest :app:assembleRelease`
- Dashboard'u bilgisayarda sentetik veriyle denemek için:
  `./gradlew :app:testDebugUnitTest --tests '*DevServerTest*' -Pdevserver=600` → `http://127.0.0.1:8000` (şifre `deneme123`).
