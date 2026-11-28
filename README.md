# Yürüyüş

Android için yürüyüş uygulaması: gün boyu adım sayar (telefonun adım sensörü, app kapalıyken de), ekran kapalıyken yürüyüşü GPS ile kaydeder, günlük hedef ve seri tutar, yakındaki rotaları ve parkları bulur.

## Kurulum

1. Telefondan [son sürümün](../../releases/latest) sayfasına gir, `yuruyus.apk` dosyasını indir.
2. Dosyayı aç. Android "bilinmeyen kaynak" izni sorarsa tarayıcına izin ver.
3. App ilk açılışta Fiziksel aktivite ve Bildirim izni ister, yürüyüşe başlarken de Konum izni.

Yeni sürüm kurmak için aynı adımları tekrarla; veriler silinmez.

## Yapı

- `www/` — uygulamanın kendisi (HTML/JS, harita: Leaflet + OpenStreetMap)
- `android/` — Capacitor Android projesi
  - `StepsPlugin.java`, `StepStore.java`, `StepWorker.java`: adım sensörü ve 15 dakikada bir arka plan kaydı
  - Arka plan konumu: `@capacitor-community/background-geolocation`
- `.github/workflows/apk.yml` — her push'ta APK'yı derler. `KEYSTORE_B64` ve `KEYSTORE_PASS` secret'ları varsa imzalı sürümü Releases'e koyar.
