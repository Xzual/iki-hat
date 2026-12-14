# İki Hat 9.0 • Deneysel sürüm

## A15 üzerinde ilk deneme

**Ayarlar → USB performansı → 8.0 uyumlu → ARM64 + toplu alım** yolunu izle. Uyumluluk modunu ilk denemede kapat. Bağlıysan USB Wi-Fi’yi kesip aynı modeme tekrar bağlan. Etkin profilin adına bak. VPN kapalıyken 6 MB testini çalıştır ve ayrıntıları kopyala.

Yeni profil açılamıyorsa veya hız düşük kalıyorsa **Toplu alım**, **ARM64** ve **8.0 uyumlu** seçenekleri tek tek denenebilir. Her seçim bir sonraki USB oturumunda uygulanır. Kayıtlı ağları silmek gerekmez.

## Sonuçlar

| Denetim | Gözlem |
|---|---|
| Özgün sürücü | Sanal USB-N14 için 128 adet 3.860 baytlık alım isteği |
| Yeni sürücü | Aynı düzenekte 64 adet 16.384 baytlık alım isteği ve taklit aygıtta toplu alım ayarının etkinleşmesi |
| Çoklu kayıt ayrıştırma | 65.536 farklı uzunluk, eksik kayıt, kapasite sınırı ve bellek ayırma hatası testleri geçti. Geçerli kayıtlar sıralarını korudu. |
| ARM64 Linux | Uygulamaya eklenen başlatıcı ve çekirdek, 4 KiB ve 16 KiB sayfalı ARM64 Linux benzetiminde USB aygıtını tanıdı, wlan0 açıldı ve süreçler kapandı. |
| ARM64 kablosuz ağ | Ayrı bir test çekirdeği ve sanal erişim noktasıyla tarama, WPA2, DHCP, sayaçlar, 16 × 16 KiB gidiş dönüş ve 1 MiB alım doğrulandı. Test radyoları APK’ya alınmadı. |
| RISC-V yolu | Bir ve iki sanal çekirdekte tarama, WPA2, DHCP, DNS, TLS ve 262.144 baytlık dosya aktarımı geçti. 16 VPN oturumunda 64 TCP ve 128 UDP işlemi kontrol edildi. |
| Geçiş ve iptal | JVM üzerinde ARM64 ilk açılış hatası taklit edildi. USB aktarımı ve parola gönderimi öncesinde yeni anahtarla yedek başlatıldı. Yanlış parola ve iptal ayrıca sınandı. |
| Ekranlar | Android 15 ve 17 için Robolectric testlerinde profil değişikliği, etkin profil, yedeğe dönüş ve eski seçenekler kontrol edildi. |
| APK | Sürüm kodu 90. V3 imzası, 16 KiB hizalaması ve paket içerikleri kontrol edildi. 8.0 ile aynı sertifika ve izinler kullanıldı. |

## Ölçümlerin sınırı

Taklit aygıtta okuma isteğinin büyümesi gerçek adaptörün o kadar veri döndüreceği anlamına gelmez. USB donanımındaki çerçeve birleştirme ve kablosuz 802.11n A-MPDU ayrı mekanizmalardır. Rapor bu ikisini ayrı sayar. TCP sıra dışı kuyruk sayacı bir paket kaybı yüzdesi vermez.

Gerçek Samsung Galaxy A15, Android’in o telefondaki süreç kısıtları, USB-N14 donanımı ve iki modemin canlı internet bağlantıları bu testlerde kullanılamadı. 9.0 için fiziksel hız, pil veya sıcaklık sonucu yoktur. APK root gerektirmez.

APK SHA-256 `87a815f192d6be7efe003e2ccf7784ce65b6e4a0041c7dc6f93e249c9307d1ed`
