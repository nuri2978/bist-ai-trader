# BIST AI Trader Android – V1.0

Borsa İstanbul pay piyasası için **sanal portföylü** analiz ve otomatik sanal işlem uygulaması.
"AI Crypto Trader" uygulamasının mimarisi (Compose + MVVM + Room, sağlayıcı failover'ı, günlük
hedef/zarar limiti, "Neden?" açıklamaları, net masraf hesapları, Robolectric testleri, imzalı
release APK iş akışı) temel alınmıştır.

> **Önemli:** V1.0 **gerçek para ile işlem yapmaz**; tüm alım-satımlar sanal portföydedir.
> Günlük **net %1** bir **ölçüm hedefidir, kâr vaadi değildir**. **Geçmiş başarı gelecekteki
> sonucu garanti etmez.** Uygulama yatırım tavsiyesi vermez.

## Kurulum

1. GitHub → *Releases* sayfasından `app-release.apk` dosyasını indirin (Android 8.0+ / API 26+).
2. Telefonda "bilinmeyen kaynaklardan yükleme" iznini verip kurun.
3. Uygulama açılınca bildirim izni ister (sinyal/emir/hedef bildirimleri için).
4. *Ayarlar → Pil optimizasyonu* düğmesiyle uygulamayı pil optimizasyonundan muaf tutabilirsiniz
   (arka plan kontrolleri gecikmesin diye).

Kendiniz derlemek için: JDK 17 + Android SDK, `./gradlew :app:assembleRelease`.
Android SDK olmayan makinede yalnızca platformdan bağımsız `:core` modülü derlenir ve test edilir
(`./gradlew :core:test`).

APK, `KEYSTORE_BASE64` / `KEYSTORE_PASSWORD` secret'ları tanımlıysa o anahtarla, değilse CI
makinesinin debug anahtarıyla imzalanır (kurulabilir, ancak her derlemede imza değişebilir).

## Veri kaynağı modları (otomatik seçim)

| Öncelik | Mod | Ne zaman | Davranış |
|---|---|---|---|
| 1 | **Lisanslı API** | Ayarlar'a API adresi + anahtar girildiyse | **Yalnızca** bu API kullanılır. Hata verirse uygulama **size sorar** ("Tekrar dene" / "Site moduna geç"); sessizce siteye geçmez. |
| 2 | **Herkese açık site – kişisel kullanım** | API girilmemişse | Herkese açık, gecikmeli veri yayınlayan sitelerden veri alınır. |

Ekranın üstünde her zaman: kaynak adı, mod, gecikme ("15 dk gecikmeli") ve son verinin zamanı
görünür.

### Lisanslı API sözleşmesi

Aracı kurumların API'leri birbirinden farklı olduğu için uygulama tek, küçük bir JSON sözleşmesi
konuşur. Kurumunuzun API'sini bu sözleşmeye çeviren küçük bir adaptör/proxy kullanılabilir.

```
GET {adres}/v1/ping     → {"source":"Kurum X","realtime":true,"delayMinutes":0}
GET {adres}/v1/bars?symbol=THYAO&timeframe=15m|1h|1d&from=<UTC ms>&to=<UTC ms>
                        → {"bars":[{"t":<açılış UTC ms>,"o":..,"h":..,"l":..,"c":..,"v":..}]}
GET {adres}/v1/quote?symbol=THYAO → {"symbol":"THYAO","price":..,"previousClose":..,"time":<UTC ms>}
Başlık: Authorization: Bearer <anahtar>
```

Anahtar Android Keystore'daki AES-256-GCM anahtarıyla şifrelenerek saklanır, loglara yazılmaz.
"Bağlantıyı test et" `/v1/ping` çağırır. Uygulamada belirli bir aracı kuruma ait hazır bağlantı
**yoktur**.

### Herkese açık site modu – hangi site, neden?

Kurallar: kodlamadan önce her sitenin **robots.txt** dosyası ve **kullanım şartları** kontrol
edildi (30.11–01.12.2026). Otomatik erişimi açıkça yasaklayan site kullanılmadı.

| Site | Sonuç | Gerekçe |
|---|---|---|
| **Mynet Finans** (finans.mynet.com) | **Kullanılıyor** | robots.txt yalnızca `/api/`, `/mobileapi/comments/` ve iki haber yolunu yasaklıyor; hisse ve endeks sayfalarına izin var. Yasal uyarıda otomatik erişim yasağı yok, ancak içeriğin **yalnızca Mynet'in yazılı izniyle kullanılabileceği** yazıyor. Sayfa ayrıca BIST verisinin **yeniden yayınlanamayacağını** ve **en az 15 dk gecikmeli** olduğunu belirtiyor. Bu yüzden veri yalnızca cihazınızda, kişisel kullanım için işlenir. |
| Google Finance | Kullanılmıyor | Şartlar ve robots.txt izin veriyor, ancak yeni arayüz veriyi sayfaya koymuyor; yalnızca belgelenmemiş, gizlenmiş dahili bir RPC ile geliyor. Güvenilir ve bakımı yapılabilir bir kaynak değil. |
| Yahoo Finance | Elendi | `query1/query2` robots.txt: `Disallow: /`. Kullanım şartları otomatik erişimi ("robots, spiders, scrapers… any automated means") açıkça yasaklıyor. |
| İş Yatırım | Elendi | JSON uçları `/_layouts/` altında; robots.txt `/_layouts/` yolunu yasaklıyor. |
| Bigpara | Elendi | robots.txt `/api/` yolunu yasaklıyor. |
| Uzmanpara (Milliyet) | Elendi | Grafik verisi `/c/` altında; robots.txt `/c/` yolunu yasaklıyor. |
| BloombergHT | Elendi | robots.txt `/piyasa/intradaydata` ve `/grafik/*` yollarını yasaklıyor. |
| Foreks | Elendi | robots.txt `/api/` yolunu yasaklıyor. |
| Döviz.com | Elendi | Veri `api.doviz.com/api/` altında; robots.txt `/api/` yolunu yasaklıyor. |
| Stooq | Elendi | robots.txt `User-agent: *` için `Disallow: /`. |
| Investing.com | Elendi | Bot koruması robots.txt dahil her isteği 403 ile reddediyor; şartlar okunamadı. Koruma atlatılmadı. |
| Paratic | Elendi | API "dış kaynaklardan gelen isteklere kapalı" yanıtı veriyor. |
| Borsa İstanbul sitesi | Elendi | Telif notu bilgilerin yazılı izin olmadan "saklanamayacağını" söylüyor. Verisi ücretli Datastore'da. |

**Sonuç:** Şartnamedeki "en az iki bağımsız herkese açık kaynak" maddesi bu tarihte
karşılanamadı: kurallara uyan tek kullanılabilir site Mynet Finans. Failover altyapısı
(`PublicWebProvider`, sırayla deneme, 429/403'te üstel geri çekilme, "kaynak değişti" uyarısı)
eksiksiz ve testli; yeni bir kaynak `PublicSource` arayüzüyle eklenebilir.

**Mynet verisinin sınırları (uygulamada da yazar):**
- Açılış fiyatı yok. Açılış, önceki kapanışın mumun aralığına sıkıştırılmasıyla **tahmin edilir**.
- Günlük mumlar yaklaşık son 1 yıl için var; daha eskisi haftalık (kullanılmıyor).
- Gün içi veri yalnızca o günün 10 dakikalık mumları. Bunlardan **1 saatlik** mum üretilir ve
  uygulama açık kaldıkça biriktirilir. **15 dakikalık mum bu kaynakta yok.**
- Hacim TL cinsindendir; yaklaşık lot sayısına çevrilir.

**Site modunun zorunlu kuralları:**
- Yalnızca kullanıcının kendi cihazında, kişisel kullanım. Veri başka bir sunucuya gönderilmez,
  paylaşılmaz. Uygulama bu modla mağazada yayınlanmaz.
- Hisse başına en fazla **dakikada 1 istek**: tek sayfa günlük, saatlik ve anlık fiyatı birlikte
  verdiği için 60 sn önbelleğe alınır. İstekler arasında ayrıca kısa bir bekleme vardır.
- Geçmiş bir kez indirilip Room'da saklanır; sonra yalnızca yeni mumlar alınır (birkaç mum
  çakışmalı; fiyatlar kaynaklar arasında %2'den fazla farklıysa geçmiş yeniden indirilir ve
  uyarı gösterilir).
- 429/403 gelirse 1, 2, 4… dk (en çok 30 dk) geri çekilinir; varsa diğer kaynağa geçilir.
- HTML ayrıştırması yapılmaz; sayfanın kendi grafiğine verdiği gömülü JSON okunur. Yapı
  değişirse uygulama çökmez: "Kaynak değişti, güncelleme gerekli" uyarısı verir.
- Gelen veri doğrulanır: OHLC tutarlılığı, sıra, tekrar, seans dışı/tatil mumları, fiyat adımına
  uyum (uymayanlar sayılır; düzeltilmiş fiyat olabilir), oluşmakta olan mum (asla saklanmaz).

## Borsa kuralları (Ayarlar'dan değiştirilebilir)

| Kural | Varsayılan | Kaynak / doğrulama |
|---|---|---|
| Fiyat adımları | 0–19,99: 0,01 · 20–49,98: 0,02 · 50–99,95: 0,05 · 100–249,90: 0,10 · 250–499,75: 0,25 · 500–999,50: 0,50 · 1000–2499: 1,00 · 2500+: 2,50 | Borsa İstanbul "Equity Market – Market Functioning", Table-1 (doğrulandı) |
| Günlük fiyat marjı | ±%10, taban fiyat = önceki kapanış, limitler içe yuvarlanır | Aynı sayfa ("existing practice … 10%") (doğrulandı). Kapanış seansındaki ±%3 limit modellenmedi. |
| Seans | 09:40 açılış seansı, 10:00–18:00 sürekli işlem, 18:00–18:10 kapanış seansı | 09:40 dipnottan doğrulandı. Saat tablosu resim olarak yayınlandığından diğer saatler metin olarak doğrulanamadı. |
| Tatiller | 2023–2026 resmi liste; yarım günler "13:00'e kadar" (varsayılan: sürekli işlem 12:30'da, kapanış 12:40'ta biter) | "Official Holidays" sayfası (doğrulandı). **2027 tahminidir**, borsa henüz yayınlamadı. |
| Takas | T+2 | "Settlement Principles" (doğrulandı) |
| Açığa satış | Kapalı (yalnızca alış) | V1 kararı |
| Emir tetikleme | Yalnızca sürekli işlem seansında | |

## Masraf ayarları

Hepsi ayrı ayrı ayarlanır; tüm getiriler alış ve satış masrafları düşüldükten sonra **NET**
hesaplanır:
- **Aracı kurum komisyonu**: varsayılan %0,15 (kurumunuzunkini girin), isteğe bağlı asgari TL.
- **BSMV**: komisyon üzerinden %5.
- **Borsa payı**: işlem hacminin %0,0025'i (0,25 baz puan, Borsa İstanbul ücret tarifesi).
- **Kayma**: piyasa emirlerinde aleyhe 1 fiyat adımı (ayarlanabilir).

Kâr-al / zarar-kes yüzdeleri NET'tir: %2 kâr-al, iki tarafın masrafları düşüldükten sonra %2
kazandıracak brüt fiyata konur. Başa baş fiyatı da masraflar dahil gösterilir.

## Stratejiler

Gün içi (15 dk / 1 saat; veri gecikmeliyse "gecikmeli veri" uyarısıyla):
- **Açılış aralığı kırılımı**: günün ilk 30 dakikasının tepesini kapanışla aşınca al; aralığın
  dibinin altına inince veya gün sonunda sat.
- **VWAP'a dönüş**: fiyat günlük VWAP'ın %0,6 altına inince al, VWAP'a dönünce sat.
- **Momentum**: son 4 mumun getirisi > %1 ve fiyat VWAP üstündeyse al; 4 mumluk getiri
  negatife dönünce veya fiyat EMA 20 altına inince sat.
- **RSI dönüşü**: RSI(14) < 30 al, > 55 sat (günlükte de kullanılır).
- **Bollinger dönüşü**: alt bandın altında al, orta bantta sat (günlükte de kullanılır).
- **EMA kesişimi + trend filtresi**: EMA20 > EMA50 ve fiyat > EMA200 iken pozisyonda kal.

Günlük (gecikmeli veri modunda önerilen):
- **EMA 20/50/200 trend**, **MACD** (çizgi sinyalin üstünde), **endekse göre göreli güç**
  (20 günlük getiri XU100'ü geçiyor ve fiyat EMA50 üstünde).

**AI modeli:** L2 düzenlileştirmeli lojistik regresyon. Özellikler: RSI, MACD histogramı, EMA
20/50/200 uzaklıkları, Bollinger %B, 1 ve 4 mumluk getiri, hacim z-skoru, oynaklık, XU100
getirisi, günün saati. Etiket: birkaç mum sonra, gidiş-dönüş masrafını aşan yükseliş.
Gradient boosting V1'de yok.

**Değerlendirme:** kronolojik %60 eğitim / %20 doğrulama / %20 test.
- Botun stratejisi **doğrulamada** seçilir: en az 3 işlem yapmış, ortalama günlük net getirisi
  pozitif olan stratejiler arasından en yüksek ortalama günlük net getiriye sahip olan.
  Hiçbiri pozitif değilse bot **nakitte** kalır.
- Her hisse için NET kâr-al/zarar-kes ızgara aramasıyla yine doğrulamada bulunur.
- Sonuçlar **yalnızca test** döneminde raporlanır: günlük %1 hedefine ulaşılan gün oranı,
  ortalama günlük net getiri, en kötü gün, en büyük düşüş, toplam getiri ve hissenin kendisi ile
  XU100 al-tut karşılaştırması.
- Strateji al-tut'u geçemiyorsa bu açıkça yazılır.
- Backtest'e komisyon, BSMV, borsa payı, fiyat adımına yuvarlama, kayma ve **veri gecikmesi**
  dahildir: sinyal, mum kapandıktan sonra gecikme süresi dolunca ilk mumun açılışında
  gerçekleşir.

**Günlük hedef mantığı (ayarlanabilir):** gün içi net sonuç hedefe (%1) ulaşınca o gün yeni
pozisyon açılmaz. Günlük zarar limiti (−%1) aşılınca pozisyonlar kapatılır ve o gün işlem
durur. İsteğe bağlı olarak gün içi pozisyonlar seans kapanmadan kapatılır.

Her sinyalde **"Neden?"**: gösterge değerleri veya modelin en etkili 3 özelliği gösterilir.

## Sanal portföy ve bot

- Başlangıç bakiyesi (varsayılan 100.000 ₺) ayarlanabilir ve sıfırlanabilir.
- Piyasa ve limit emir verilebilir, iptal edilebilir. NET kâr-al/zarar-kes, T+2 takas tarihi,
  başa baş fiyatı, tutma süresi, portföy payı, gerçekleşen/gerçekleşmemiş K/Z, ödenen masraf,
  kazanma oranı, günlük getiri takvimi (hedefe ulaşılan günler yeşil) ve portföy değer grafiği
  vardır.
- **Bot:** açıldığı anda kontrol çalışır (15 dk beklemez). Strateji AL bölgesindeyse ve pozisyon
  yoksa **hemen** girer; aynı AL döneminde kâr-al/zarar-kes ile çıktıysa yeni AL sinyalini
  bekler. NAKİT'e geçince yalnızca **kendi açtığı** pozisyonu kapatır; elle açılanlara dokunmaz.
  Hisse başına ayrılan bakiye yüzdesi ve en fazla açık pozisyon sayısı ayarlanabilir. Bot her
  hisse için hangi stratejiyi kullandığını ve neden almadığını/satmadığını yazar.

## Arka plan ve bildirimler

- WorkManager her 15 dakikada bir kontrol eder (Android'in izin verdiği en kısa periyot).
- Gün içi stratejiler için isteğe bağlı **seans izleme servisi**: kalıcı bildirimli ön plan
  servisi, dakikada bir kontrol eder ve seans kapanınca kendini durdurur. Android 14+ için tür
  `specialUse` olarak açıklamasıyla bildirildi. `dataSync` türü Android 15'te günde 6 saatle
  sınırlı ve bir işlem gününden kısa. Android, arka plandan ön plan servisi başlatmaya izin
  vermediği için servis, seans saatlerinde uygulama açıldığında başlar.
- Bildirimler: AL/SAT sinyali, emir gerçekleşmesi/reddi, günlük hedefe ulaşıldı, günlük zarar
  limiti, veri kaynağı değişti/erişilemiyor. Ses seçenekleri sesli/sessiz/kapalı; susturma 1 sa,
  8 sa veya süresiz.

## Testler

- **Çekirdek (JVM, `:core:test`)**: referans değerli göstergeler (Wilder RSI örneği, EMA/SMA,
  Bollinger, MACD, VWAP, açılış aralığı), masraf ve NET %, başa baş, fiyat adımına yuvarlama ve
  fiyat limitleri, seans/tatil/yarım gün/T+2, backtest (TP/SL, aynı mumda önce stop, boşluklu
  açılış, veri gecikmesi, günlük hedef/zarar limiti, gün sonu kapatma), strateji seçimi
  (doğrulama/test ayrımı, nakitte kalma, geleceğe bakmama), sanal emir tetikleme (seans dışı
  bekleme, limit, fiyat bandı, açığa satış reddi, NET TP), bot girişi (AL bölgesinde pozisyonsuz
  → hemen gir; aynı bölgede çıkış sonrası bekle; yalnızca kendi pozisyonunu kapat).
  Veri kaynakları MockWebServer ile: Mynet ayrıştırma, yapı değişince çökmeme, failover, 429'da
  geri çekilme (Retry-After dahil), aynı hisse için dakikada tek istek, lisanslı API sözleşmesi
  ve yetki, **API girilince site kaynağının hiç çağrılmadığı**, önbellek ve oluşan mumun
  saklanmaması.
- **Uygulama (Robolectric, `:app:testDebugUnitTest`)**: açılış, tüm ekranlar, grafik
  kaydırma, piyasa emri, limit emri ve iptali, analiz raporu, bot anahtarı, küçük telefon ve
  tablet ekranları, Room 1→2 geçişinde verinin korunması, API anahtarının yalnızca şifreli
  saklanması, lisanslı API hatasında kullanıcıya sorulması.
- Sayılar: çekirdekte 45 JVM testi (1'i canlı kontrol, yalnızca CI'da çalışır), uygulamada
  14 Robolectric testi.
- **Canlı kontrol (CI'da ayrı, bilgilendirici adım)**: Mynet'ten XU100 ve BIST30 günlük verisi
  çekilir, her hisse değerlendirilir ve rapor release notlarına eklenir.

## Gerçek veriyle test sonuçları (CI, 01.12.2026)

CI'daki canlı kontrol adımı Mynet Finans'tan XU100 ve BIST30 hisselerinin günlük verisini çekti:
01.12.2025–30.11.2026 arası, hisse başına ~252 günlük mum. Ayrıntılı tablo her release'in
notlarında yer alır.

- Bölme: %60 eğitim / %20 doğrulama / %20 test. Test dönemi yaklaşık **son 51 işlem günü**
  (yaklaşık Eylül–Kasım 2026). Bu çok kısa bir dönem; sonuçlar istatistiksel olarak zayıftır.
- Masraflar: komisyon %0,15 + BSMV + borsa payı, 1 adım kayma, 15 dk gecikme.
- **30 hisseden 22'sinde** doğrulama döneminde ortalama günlük net getirisi pozitif strateji
  çıkmadı; bot bu hisselerde **nakitte** kalır.
- Strateji seçilen 8 hissede test dönemi:
  - **Günlük net %1 hedefine ulaşılan gün oranı: %8,1** (tüm hisse-günleri birlikte).
  - Ortalama günlük net getiri: **−%0,22**. En kötü gün: −%9,97.
  - Hissenin kendi al-tut getirisini geçen: 4/8. XU100 al-tut getirisini geçen: 6/8 (bu
    dönemde XU100 −%18,5 düştü, dolayısıyla "endeksi geçmek" çoğu zaman "daha az kaybetmek"
    demek).
  - Test döneminde pozitif toplam getiri yalnızca 2 hissede (THYAO Bollinger dönüşü +%8,25,
    ancak hissenin al-tut getirisi +%10,05'ti; OYAKC AI modeli +%2,23).
- **Sonuç:** bu veri ve dönemde hiçbir strateji günlük net %1 hedefine düzenli olarak
  yaklaşmadı. Çoğu hissede en dürüst bot kararı nakitte kalmaktı. Gün içi (15 dk/1 saat)
  stratejiler gerçek veriyle değerlendirilemedi: site 15 dk mum sunmuyor, 1 saatlik geçmiş ise
  uygulama kullanıldıkça birikiyor.

Geçmiş başarı gelecekteki sonucu garanti etmez.

## Mimari

```
core/   (saf Kotlin/JVM – SDK'sız derlenir ve test edilir)
  market/      fiyat adımları, fiyat limitleri, seans/tatil takvimi, masraf modeli
  indicators/  EMA, RSI, MACD, Bollinger, VWAP, açılış aralığı
  strategy/    stratejiler + "Neden?"
  ml/          özellikler, lojistik regresyon
  backtest/    gecikme/masraf/TP-SL/günlük hedef dahil backtest, 60/20/20 değerlendirme
  data/        MarketDataProvider, LicensedApiProvider, PublicWebProvider (failover),
               RateLimiter, BarValidator, MarketDataService (önbellek), DataSourceManager
  portfolio/   sanal aracı kurum (emirler, pozisyonlar, T+2, günlük defter)
  bot/         otomatik sanal işlem kararları
app/    (Android) Room, DataStore, Android Keystore, WorkManager, ön plan servisi,
        Compose (Material 3) ekranlar: Piyasa, Hisse detayı, Analiz, Portföy, Bot, Ayarlar
```

Room veritabanı şema sürümü 2'dir. Yıkıcı geri dönüş (destructive fallback) kapalıdır; eksik
bir geçiş portföyü silmek yerine hata verir.
