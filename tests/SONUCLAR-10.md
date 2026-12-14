# İki Hat 10.0 test notları

APK imzası (v3), paket kimliği, izin listesi ve 16 KiB ZIP hizalaması doğrulandı. Sürüm kodu 100. 9.1 ile aynı imzayı, izinleri, assets/ ve lib/ içeriğini kullanıyor.

- Android 15 ve Android 17 için Robolectric ortamında toplam 14 arayüz ve uygulama testi geçti. Sistem teması, pil tasarrufu, gelişmiş bölüm, grafik, indirme hattı, VPN onayı, uygulama kuralları, kural değişimini iptal etme, geçmişi temizleme, tarayıcı ve dosya kaydı sınandı.
- Android 17 ortamında 22 USB oturum ve tekrar deneme testi, 8 hızlı kontrol testi, 4 kullanım ve VPN istatistik testi ile 2 uygulama seçici testi geçti.
- Yerel ağ ve benzetim kontrollerinde tek ve çift hat indirme, doğrulayıcı değişikliği, kesintiden devam, süreç kapanması, kısmi veri bozulması, tarayıcı, yükleme, yönlendirme, VPN aktarımı, kullanım sayaçları, USB ve bağlantı kurulum testleri geçti.
- İndirme ve oturum testi için tests/resume/run.sh ile tests/retry/run.sh, sayaçlar için tests/usage/run.sh ile tests/usage/storage.sh, hızlı işlemler için tests/quick/run.sh kullanılabilir. Android testleri uygun Robolectric ortamı gerektirir.
- VPN paket okuma denemesi izole testte işlemci süresini azalttı. Soket aktarımında tutarlı hız kazancı doğrulanamadığından PacketPipe.java 9.1 haliyle bırakıldı. Kullanım takibi yeni bir işlemdir. İstenirse Veri kullanımı ekranından sonraki oturumlar için kapatılabilir.
- Görseller uygulamanın Android test ortamında oluşturduğu ekranlardır. Trafik, hız, ağ adları ve uygulama listeleri örnektir. Galaxy A15, USB-N14, One UI widget yerleşimi, kablosuz hız, pil tüketimi ve fiziksel Android güncellemesi bu ortamda sınanmadı.
