# ARM64 konuk Linux başlangıç dosya sistemi

Bu dizin UML çekirdeği için bellekte çalışan ARM64 kullanıcı alanını üretir.
Derleme adımları geliştiriciler içindir. Telefon üzerinde kurulum aracı veya
yönetici izni gerekmez.

## Derleme

Linux, Python 3.10 veya üstü, Go 1.24.6, OpenSSL ve curl gerekir.
Proje kökünden, yalnızca bu derleme için ayrılmış bir çalışma dizini seçin.

```sh
sh vm/armguest/build.sh /tmp/armfs9
```

Derleme sonunda `/tmp/armfs9/root.gz` sıkıştırılmış newc arşividir.
`/tmp/armfs9/root` incelemeye ve ayrı testler hazırlamaya yarar.
Her derleme bu iki çıktıyı ve `linkagent` programını yeniler.
Aygıt düğümleri yalnızca arşivde oluşturulur. İlk indirmeden sonra
`pkg/` ve `rt2870.bin` korunduğunda ağ bağlantısı gerekmez.

Bağlantı programı `vm/linkagent.go`, `vm/vpn.go` ve `vm/vendor` kullanılarak
statik derlenir. Go bağlayıcısı segmentleri 64 KiB sınırına yerleştirir.
Paketleme sırasında her ELF dosyasının ARM64 olduğu, yüklenen segmentlerin
en az 16 KiB hizaya sahip olduğu ve dosya ile bellek adreslerinin sayfa
içi konumlarının eşleştiği doğrulanır.

## Başlatma

UML çekirdeğinde gzip initramfs, ELF, betik çalıştırma, devtmpfs, proc,
sysfs, tmpfs, vektör ağ sürücüsü, IPv4, UNIX ve paket soketleri bulunmalıdır.
USB/IP VHCI, cfg80211, mac80211, rt2800usb RT53xx desteği, ürün yazılımı
yükleyicisi ve WPA2 şifreleme desteği çekirdeğe gömülüdür. Açılışta modül
yüklenmez.

`init` dosya sistemlerini bağlar, `lo` arayüzünü açar ve `vec0` için
`10.245.77.2/24` adresiyle 1500 bayt MTU ayarlar. Bu ağda varsayılan rota
yoktur. Uygulamanın yerel TCP köprüsü `10.245.77.1` adresindedir. Uygulama
başlatıcısı `ikport` ve tek oturumluk `ikkey` değerlerini konuk çekirdeğe
aktarır. Bağlantı programı bunları `/proc/cmdline` üzerinden okur.
Konuk, uygulamaya CTL, USB ve DATA kanallarını kendisi açar.

USB adaptörü hazır olduğunda `vm/guest/online` ve `vm/guest/set-lease`
betikleri kablosuz istemciyi, DHCP, DNS ve varsayılan rotayı yalnızca
`wlan0` üzerinde yönetir. Geçici bağlantı bilgileri bellekte tutulur.
Açılış betiği oturum açma ekranı, uzaktan erişim servisi veya etkileşimli
kabuk çalıştırmaz. Bağlantı programı durunca konuk kapanır.

## Kaynaklar ve doğrulama

`SOURCES.txt` indirme adreslerini ve SHA-256 özetlerini listeler.
`index.json` imzalı Alpine Linux v3.22 aarch64 paket dizininden alınan
sürümleri, kontrol verisi özetlerini ve aports sürüm kimliklerini içerir.
Paket dosyalarının SHA-256 özetleri ayrıca sabitlenmiştir.
`assemble.py` her pakette Alpine imzasını, kontrol verisini ve imzalı
veri özetini doğrular. Ralink ürün yazılımı ayrıca SHA-256 ile denetlenir.

Paketlerin sürümleri ve aports kaynakları `vm/guest` ile aynıdır.
Yamalar, derleme tarifleri ve GPL ile LGPL kapsamındaki kaynak arşivleri
`vm/guest/upstream` altındadır. OpenSSL kaynak arşivinin adresi
`SOURCES.txt` içinde, SHA-512 değeri `vm/guest/upstream/openssl/APKBUILD`
içindedir. Ürün yazılımı dahil lisanslar `vm/guest/licenses` dizininden
konuk arşivinin `/licenses` dizinine kopyalanır.
