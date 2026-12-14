<div align="center">

# İki Hat

**Android’de telefon Wi-Fi ve USB Wi-Fi bağlantılarını aynı anda kullan.**

![Android 10+](https://img.shields.io/badge/Android-10%2B-117a65)
![ARM64](https://img.shields.io/badge/ARM64-USB--N14-5454aa)
![10.0 Deneysel](https://img.shields.io/badge/10.0-deneysel-b45309)

[Kurulum](#kurulum) · [Kullanım kılavuzu](docs/KILAVUZ.md) · [Derleme](#derleme) · [Test sonuçları](tests/SONUCLAR-10.md)

<img src="docs/temalar.png" width="640" alt="İki Hat ana ekranı koyu ve açık temada. Yeşil çizgi telefonun, mor çizgi USB adaptörünün indirme hızını gösteriyor.">

<sub>Android test ortamından ekran görüntüleri. Hız değerleri örnektir.</sub>

</div>

Bir dosyayı indirirken tarayıcının diğer modemden internete çıkmasını istiyorsan indirme uygulamasına **USB**, tarayıcıya **Telefon** seç. İstersen bir uygulamanın yeni bağlantılarını iki hatta da dağıtabilirsin. Telefonu rootlamak veya harici VPN sunucusu kurmak gerekmez.

| Seçim | Ne olur? | Örnek |
| --- | --- | --- |
| Telefon | Uygulama telefonun dahili Wi-Fi bağlantısını kullanır. | Görüntülü görüşme |
| USB | Trafik ikinci modeme bağlı USB adaptöründen geçer. | Büyük dosya indirme |
| Çift hat | Yeni bağlantılar tahmini hız ve mevcut yüke göre dağıtılır. | Paralel indirme |
| Sistem | Bağlantıyı Android yönetir. | Özel kural gerektirmeyen uygulamalar |

> **Hızlar her zaman toplanmaz.** Tek bir TCP veya QUIC bağlantısı bir hatta kalır. İki Hat’ın indirme yöneticisi, sunucu doğrulanabilir dosya aralıklarını destekliyorsa aynı dosyanın farklı parçalarını iki modemden indirebilir.

## Kurulum

| Gereksinim | Ayrıntı |
| --- | --- |
| Telefon | ARM64, Android 10 veya üzeri, USB host / OTG. Hedef cihaz Samsung Galaxy A15 (SM-A155F). |
| USB Wi-Fi | ASUS USB-N14, USB kimliği `0b05:17e8`. Başka bir adaptörün aynı şekilde çalışacağı varsayılmamalı. |
| İkinci modem | 2,4 GHz ve WPA2 Kişisel. Adaptör için yeterli güç sağlayan bir OTG bağlantısı veya dock. |
| ARM64 profili | Android 11 ve üzeri. Cihazın işlem kısıtlamalarına bağlı olarak yedek profil kullanılabilir. |

1. [Kaynak koddan APK oluştur](#derleme) ve telefona kur. Güncelleme için kurulu sürümle aynı imza gerekir.
2. **Ana ekran → Telefon Wi-Fi** üzerinden ilk modeme bağlan.
3. USB adaptörünü tak. **USB Wi-Fi** satırına dokun, Android’in USB iznini ver ve ikinci ağı seç.
4. İstersen **Bu ağı hatırla** kutusunu işaretle. Yeniden takıldığında bağlantı için **Ayarlar → USB takılınca son kayıtlı ağa bağlan** seçeneğini aç.
5. **Uygulamalar** bölümünde hatları seç veya ana ekranda **Tüm uygulamalar** seçeneğini aç. **Başlat** düğmesine dokun ve Android’in yerel VPN isteğini incele.

**İlk deneme için** Ayarlar → USB performansı bölümünde **ARM64 + toplu alım** profilini seçip USB bağlantısını yenile. Bağlantı kararsızlaşırsa **8.0 uyumlu** profiline dönebilirsin.

## Günlük kullanım

![Uygulama bazında hat seçimi, dosya indirme ve ayarlar](docs/ekranlar.png)

- **Ana ekran** iki hattın hızını ayrı gösterir. Grafiğe dokunarak günlük ve aylık VPN tüketimine bakabilirsin.
- **Dosyalar** bölümünde tarayıcıdan indirme başlatabilir, sıradaki her dosyaya ayrı hat atayabilir ve yükleme için farklı bir hat seçebilirsin.
- **Kesilen indirme** için aynı doğrudan HTTPS adresini tek hatla yeniden gir. Uygulama yerel dosyayı ve sunucudaki sürümü doğrular. Uygun üç kısmi dosyaya kadar 24 saatlik devam desteği vardır.
- **Hızlı ayarlar ve widget** önceden onayladığın VPN kurallarını başlatıp durdurur. VPN’i durdurduğunda USB bağlantısı açık kalır.

## Nasıl çalışıyor?

```mermaid
flowchart TD
    A[Seçilen Android uygulamaları] --> B[Yerel VPN]
    B --> C[Bağlantı başına hat seçimi]
    C --> D[Telefon Wi-Fi]
    C --> E[Konuk Linux ve rt2800usb]
    F[İki Hat indirme yöneticisi] --> D
    F --> E
    D --> G[Birinci modem]
    E --> H[USB-N14] --> I[İkinci modem]
```

Android USB host arayüzü adaptörü uygulama içinde çalışan Linux ortamına bağlar. Telefonun çekirdeği değişmez. [ARM64 UML](vm/uml9/README.md) ve [RISC-V](vm/rvvm/BUILD-TR.md) yolları ile [USB toplu alım sürücüsü](vm/rt9/README.md) ayrı belgelenmiştir.

## Gizlilik ve sınırlar

- Yerel VPN IPv4 TCP ve UDP trafiğini yönlendirir. Ek şifreleme veya anonimlik sağlamaz. Android başka bir VPN’i kapatabilir.
- Kayıtlı Wi-Fi erişim anahtarları Android Keystore yardımıyla şifrelenir. Kullanım sayaçları cihazda tutulur, kapatılabilir ve sıfırlanabilir. Geçmiş dosya adreslerini saklamaz.
- Çift hat iki farklı IP adresi kullanabilir. IP değişikliğine duyarlı oturumlarda tek hat seç. Bir hat koparsa mevcut bağlantılar kesilebilir.
- 10.0 deneysel bir sürümdür. [Test notlarında](tests/SONUCLAR-10.md) fiziksel cihazda ölçülmeyen noktalar ayrıca belirtilmiştir.

## Derleme

Linux, JDK 17, Android API 35, Build Tools 35, NDK r27c, Go 1.24.6 ve Python 3 kullanılır. Önce [derleme kılavuzundaki](docs/KILAVUZ.md#derleme) çekirdek, sürücü, konuk sistem ve yerel kitaplık adımlarını tamamla. Ardından kendi imza deponla proje kökünde çalıştır.

```bash
export ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
export BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
export KEYSTORE="$HOME/ikihat.p12"
read -rs -p "İmza deposu parolası " PASS
export PASS
bash build.sh
unset PASS
```

Çıktı üst dizinde `IkiHat-10.apk` olarak oluşur. İmza anahtarları bu depoya dahil değildir.

### Hızlı testler

JDK 17 ile aşağıdaki kontrolleri fiziksel adaptör olmadan çalıştırabilirsin.

```bash
sh tests/router/run.sh
sh tests/pipe/run.sh
sh tests/usage/run.sh
sh tests/resume/run.sh
```

Hata bildirirken Android sürümünü, USB kimliğini, etkin profili ve sorunu tekrarlama adımlarını ekle. Ağ adlarını, parolaları ve özel dosya adreslerini paylaşma.

## Lisans bilgileri

Üçüncü taraf bileşenlerin lisansları [licenses](licenses/) ve ilgili kaynak dizinlerinde bulunur. Bu lisanslar kendi bileşenleri için geçerlidir. İki Hat’a özgü kod için ayrıca bir lisans belirtilmemiştir.
