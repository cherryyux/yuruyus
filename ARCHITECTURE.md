# Yürüyüş — kod haritası

Android için aktivite uygulaması: gün boyu adım sayar, yürüyüş, koşu ve bisiklet sürüşünü GPS'le kaydeder, yürürken ritmi (dakikadaki adım) ve kardiyo dakikalarını gösterir, metronom çalar, yoga ve spor gibi GPS'siz aktiviteleri elle eklemeye izin verir, günlük hedef ve seri tutar, yakındaki rotaları ve parkları bulur, sık gittiğin yerleri hatırlar.

Arayüz tek bir HTML dosyası (`www/index.html`). Capacitor bu dosyayı Android uygulamasının içine koyuyor. Telefon sensörleri ve arka planda çalışan işler için Java kodu var.

## Büyük resim

```
www/index.html  (arayüz + mantık, veriler localStorage'da)
   │
   ├─ StepsPlugin.java ── adım sensörü, otomatik kayıt, yerler, güncelleme, metronom
   │     ├─ StepStore / StepWorker ── adımları gün gün saklar, 15 dakikada bir arka planda kaydeder
   │     ├─ Metronome / MetronomeService ── ekran kapalıyken, GPS kaydı yokken de tık sesi çalar
   │     ├─ AutoWalk / AutoWalkService / TransitionReceiver ── yürümeye başladığını fark edip GPS kaydı başlatır
   │     └─ Places ── bir yerde bir süre kaldığını fark eder, "burayı kaydedeyim mi?" diye sorar
   │
   ├─ @capacitor-community/background-geolocation ── ekran kapalıyken GPS
   └─ İnternetten: harita (OpenStreetMap + Leaflet), rota/park arama (Overpass), hava durumu (Open-Meteo)
```

## Dosya haritası

| Dosya / klasör | Ne iş yapar |
|---|---|
| `www/index.html` | Uygulamanın tamamı: görünüm (CSS) ve kod (JS). |
| `www/sw.js` | Service worker: internet yokken açılmayı sağlar. |
| `www/vendor/leaflet.*` | Harita kütüphanesi (Leaflet), internetsiz de yüklensin diye repoda. |
| `www/vendor/capacitor.js` | Capacitor'ın tarayıcı tarafı. APK derlenirken otomatik kopyalanır. |
| `android/app/src/main/java/com/cherryyux/yuruyus/` | Java kodu (aşağıda). |
| `.github/workflows/apk.yml` | Her push'ta APK'yı derler; `KEYSTORE_B64` ve `KEYSTORE_PASS` secret'ları varsa imzalı sürümü Releases'e koyar. |
| `capacitor.config.json` | Uygulama kimliği (`com.cherryyux.yuruyus`) ve adı. |

## `www/index.html` içinde ne nerede

Kod `/* ---------- bölüm ---------- */` başlıklarıyla ayrılmış. Bu başlıkları editörde arayarak bul.

| Bölüm | Ne yapıyor |
|---|---|
| Başlangıç (`const KEY=`, `DEF=`, `TYPES=`) | Ayarların varsayılanları, aktivite türleri (yürüyüş, koşu, bisiklet, yoga, spor, dans, diğer) ve hangisinin GPS/adım kullandığı. `db` bütün verinin tutulduğu nesne. |
| `format` | Süre, mesafe, tempo ve tarih yazdırma. |
| `geo` | `hav`: iki nokta arası mesafe (haversine formülü). |
| `speech` | Sesli okuma (Türkçe ses varsa). |
| `days & goals` | Günlük toplamlar (`buildIdx`), hedefe ne kadar kaldı (`goalVal`), seri (`streakInfo`). |
| `maps` | Leaflet haritasını kurar. |
| `weather` | Open-Meteo'dan hava durumu (anahtar gerekmez), 15 dakikada bir. |
| `cadence (adım/dk)` | Ritim: son 30 saniyedeki adımlardan dakikadaki adım sayısını hesaplar (`cadNow`). Adımlar kaydın her dakikasına dağıtılır (`CAD.min`); 100 ve üstü adım atılan dakikalar kardiyo sayılır (`cardioMin`). Eşikler `CARDIO=100`, `BRISK=130` (tempolu). |
| `metronome` | Metronom düğmesi ve tempo seçimi (−/+ 5, sayıya basınca elle yazılır, 60–200). Telefonda Java'daki `MetronomeService`'i çalıştırır, tarayıcıda Web Audio ile tık sesi üretir. Kayıt bitince kendiliğinden durur. `metSync` 5 saniyede bir telefondaki metronomun gerçekten çalıp çalmadığını sorar; bildirimden durdurulursa düğme de kapanır. |
| `tracking` | Kayıt motoru: `startWalk`, `pauseWalk`, `resumeWalk`, `stopWalk`, `endWalk`. GPS noktaları `onPos`'a gelir. Adım kaynağı sırayla: telefonun adım sensörü, yoksa ivmeölçer, o da yoksa mesafeden tahmin. Adımlar GPS'e bağlı değil; GPS çalışmazsa `keepAlive` app'i uyanık tutar. |
| `pocket` | Cepteyken kullanılan büyük yazılı sade ekran. |
| `follow` | Daha önceki bir rotayı haritada takip etme. |
| `goal view`, `history` | Hedef ekranı ve geçmiş aktiviteler. |
| `discover` | `findNear`: yakındaki yürüyüş rotalarını ve parkları OpenStreetMap'in Overpass servisinden bulur. |
| `views` | Sekmeler arası geçiş (`show`, `renderView`). |
| `settings` | Hedef türü (adım/km/dakika), yazı boyutu, renk paleti, dışa aktarma. |
| `add activity by hand` | GPS'siz aktiviteyi elle ekleme. |
| `places` | Kayıtlı yerler ve ziyaretler; Java'daki `Places` ile konuşur. |
| `self-update from GitHub releases` | GitHub'da yeni APK var mı bakar (app her açıldığında, en sık 10 dakikada bir; Ayarlar'daki düğmeyle de), varsa indirip kurar. |
| `battery & version (settings)` | Ayarlar'da sürüm numarası ve "Güncellemeyi kontrol et" düğmesi. Pil kısıtlaması açıksa uyarır ve kaldırmayı ister; açık kalırsa Android app'i arka planda duraklatabilir. İlk açılışta bir kere sorar. |
| `events`, `tick`, `init` | Tıklamalar, saniyelik güncelleme ve açılış. |

## Veri nerede duruyor

Her şey telefonda. Hesap yok, sunucu yok.

- **`localStorage` → `yuruyus.v1`:** `db` nesnesi: `walks` (aktiviteler, GPS izleriyle; yürüyüş ve koşularda `cad` ortalama adım/dk, `cardio` kardiyo dakikası), `manual` (elle girilen adımlar), `settings` (`metroBpm`: metronom temposu dahil), `places` (kayıtlı yerler), `visits` (yer ziyaretleri), `pend` (henüz adı verilmemiş, kaydedilmeyi bekleyen yerlerdeki duraklar).
- **`localStorage` → `yuruyus.active`:** Devam eden kayıt (kardiyo dakikaları `cadMin` dahil). Uygulama kapanıp açılırsa kayıt buradan geri yüklenir.
- **Java tarafı (`SharedPreferences`):** Gün gün adım sayıları (`StepStore`), otomatik kaydedilip uygulamanın henüz almadığı aktiviteler (`AutoWalk`), yer adayları (`Places`). Uygulama açılınca `takeAutoWalks` ve `takeStays` ile bunları alıp `db`'ye ekler.

Telefonun depolaması dolarsa kayıt başarısız olur ve ekranda uyarı çıkar.

## Android tarafı

| Dosya | Ne iş yapar |
|---|---|
| `StepsPlugin.java` | JS ile Java arasındaki köprü. Metotlar: `start`, `read`, `getState`, `setAuto`, `stopAuto`, `setManual`, `takeAutoWalks`, `setPlaces`, `getPlaceCandidate`, `dismissCandidate`, `takeStays`, `installUpdate`, `metronome`, `getMetronome`, `keepAlive`, `batteryStatus`, `requestBattery`. Her adım olayında adımın gerçek zamanını (`t`) da gönderir; ritim hesabı buna dayanır. |
| `StepStore.java` | Telefonun adım sayacı açılıştan beri toplam sayıyı verir. Bu dosya son okumayı hatırlayıp farkı o güne ekler. |
| `StepWorker.java` | Uygulama kapalıyken de yaklaşık 15 dakikada bir uyanıp adımları kaydeder (WorkManager). |
| `AutoWalk.java` | Otomatik kayıt ayarları; Google Play services'ten "yürümeye/sürmeye başladı" haberlerini ister. |
| `TransitionReceiver.java` | Bu haberleri alır; aktivite başlayınca kaydı başlatır. |
| `AutoWalkService.java` | Uygulama kapalıyken GPS'le kaydeden arka plan servisi. Birkaç dakika hareket olmazsa kaydı bitirir; yürüyüşten bisiklete geçersen yeni aktivite başlatır. Adımları dakika dakika sayıp kardiyo dakikalarını (`cardio`) da kaydeder. |
| `KeepAliveService.java` | GPS çalışmadan süren bir aktivitede (yoga, dans, konum izni yokken ya da konum kapalıyken yürüyüş) app'i uyanık tutan ön plan servisi. Böylece ekran kapalıyken de adım, ritim ve kardiyo dakikaları canlı sayılmaya devam eder. GPS'li kayıtta bu işi GPS servisi zaten yapıyor. |
| `Metronome.java` | `MetronomeService`'i başlatıp durduran kısa yardımcı. |
| `MetronomeService.java` | Seçilen tempoda kısa tık sesi çalan ön plan servisi (bildirimde "Metronom açık" görünür, oradan durdurulabilir). Ön plan servisi olduğu için Android onu arka planda dondurmaz; GPS kaydı olmasa da çalışır. Kulaklık ya da Bluetooth bağlantısı değişip ses çıkışı bozulursa yenisini kurup devam eder. Müziği durdurmaz, üstüne çalar. |
| `Places.java` | Telefon durunca bir konum alır; orada yeterince kalırsan "durak" sayar, bilinmeyen bir yerse bildirimle kaydetmek isteyip istemediğini sorar. |
| `BootReceiver.java` | Telefon yeniden başlayınca ya da uygulama güncellenince otomatik kayıt kurulumunu yeniler. |
| `MainActivity.java` | Uygulamanın ana ekranı. |

## Dış servisler

| Servis | Ne için | Anahtar |
|---|---|---|
| OpenStreetMap karoları + Leaflet | Harita | Gerekmez |
| Overpass API (`overpass-api.de`, yedeği `overpass.kumi.systems`) | Yakındaki rota ve parkları bulmak | Gerekmez |
| Open-Meteo | Hava durumu | Gerekmez |
| GitHub Releases | Yeni APK kontrolü ve indirme | Gerekmez |
| Google Play services | Yürümeye/sürmeye başladığını fark etmek | Telefonda kurulu olmalı |

## Yayınlama

`main` dalına her push `apk.yml`'ı çalıştırır, APK derlenir ve imzalıysa Releases'e konur. Telefondaki uygulama yeni sürümü görüp indirmeyi önerir. Web sürümü yayınlanmıyor; uygulama sadece APK olarak dağıtılıyor.
