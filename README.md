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

## SOXL Akıl Hocası (SOXLUSDT perp)

Binance Futures **SOXLUSDT** perp için canlı "şimdi ne yapayım?" danışmanı. 5x–10x kaldıraçla birkaç dakikalık kısa işlemler (birkaç dolarlık hedefler) için yazıldı. Açık konuşur. Örnek: "30.73'e limit long koy, dolunca TP 30.88, stop 30.62; 10x'te ≈ +$4.6 / −$3.7".

**Nasıl açılır**
- Tablette: uygulama çalışırken tarayıcıda **`http://127.0.0.1:8000/hoca/`** (dashboard'un sağ üstündeki "SOXL Akıl Hocası →" bağlantısı da buraya gider). Şifre istemez; yalnızca herkese açık piyasa verisi gösterir.
- Telefondan: **`http://<tablet-tailscale-adı>:8000/hoca/`**.
- Uygulamasız: GitHub Pages adresi (`docs/` klasörü). Bu durumda veri doğrudan tarayıcıdan Binance'ten çekilir; tarayıcı engellerse sayfa seni uygulama adresine yönlendirir.
- Denemek için adresin sonuna `?demo` ekle (sentetik veri).

**Ne yapar**
- Veri: 1 dk mumlar (son 25 saat), 500 kademe emir defteri + canlı ilk 20 kademe, canlı işlemler (taker akışı), mark/endeks fiyatı, funding, açık pozisyon (OI), long/short oranları, 24 saatlik aralık.
- Rejim tespiti: **trend yukarı / trend aşağı / range (yatay bant) / kararsız**, sıkışma (Bollinger) ve sert hareket uyarısı.
- Seviyeler: 1 dk ve 5 dk dönüş noktaları, range tepesi/dibi, VWAP, emir defteri duvarları, 24 saatlik zirve/dip, yuvarlak sayılar. Bunlar güce göre kümelenir.
- Karar: **LONG / SHORT / RANGE (dipte al, tepede sat) / BEKLE**. Giriş (limit veya hemen), TP, stop, dolar cinsinden kâr/zarar (komisyon dahil), yaklaşık likidasyon fiyatı, stop'a göre güvenli kaldıraç ve TP'ye tahmini süre verilir. BEKLE derken hangi kırılımda girileceği de söylenir.
- Uyarılar: trende karşı işlem, ters akış, VWAP'tan aşırı uzaklık, araya giren direnç/destek, ters yöne girince likidasyon riski, ABD seans saatleri, funding zamanı, kalabalık long/short tarafı, komisyonun küçük hedefleri yemesi.
- **Pozisyonum var:** giriş, kaldıraç ve marjin girilince "TUT / KÂR AL / KÂRI CEBE KOY / ZARARI KÜÇÜLT / ZARARI KES / KAPAT" der, TP ve stop önerir.
- **Karne:** Aynı kurallar son ~21 saatin 1 dk mumlarında geçmişe dönük test edilir (işlem sayısı, kazanç oranı, net $, en kötü düşüş). Canlı sinyaller de kaydedilir; TP'ye mi stop'a mı gittiği takip edilir.
- Ayarlar: marjin, kaldıraç, kâr hedefi, süre, maker/taker komisyonu, bakım marjini, sinyal sesi, ekranı açık tutma.

> Kurallara dayalı bir analizdir, kesinlik yoktur. Karneyi takip et; kurallar o gün işe yaramıyorsa sen de dikkatli ol. Likidasyon fiyatı yaklaşıktır; kesin değer Binance'teki pozisyon ekranındadır.

Kod: `docs/engine.js` (analiz motoru, saf JS), `docs/hoca.js` (veri + arayüz). Testler: `node --test hoca-test/*.test.js`. Uygulama `docs/` klasörünü APK'ya koyar ve `/hoca/` altında sunar; Binance futures verisini `/hoca/fapi/...` üzerinden aktarır. Bu aktarım yalnızca herkese açık GET uç noktalarına izin verir.

## Geliştirme
- Her push'ta GitHub Actions birim testleri çalıştırır, APK'yı derler ve **Releases**'a yükler (`.github/workflows/build.yml`). APK, depodaki sabit debug anahtarıyla imzalanır; böylece güncellemeler üst üste kurulabilir.
- Yerelde: `./gradlew :app:testDebugUnitTest :app:assembleRelease`
- Dashboard'u bilgisayarda sentetik veriyle denemek için:
  `./gradlew :app:testDebugUnitTest --tests '*DevServerTest*' -Pdevserver=600` → `http://127.0.0.1:8000` (şifre `deneme123`).
