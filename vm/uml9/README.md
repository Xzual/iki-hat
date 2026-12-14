# İki Hat 9 için ARM64 konuk çekirdeği

Bu dizin Android uygulamasının kendi kullanıcı kimliğiyle çalıştıracağı User-Mode Linux (UML) çekirdeğini ve ona eşlik eden küçük yürütülebilir dosyayı üretir. Telefonun çekirdeği ve önyükleme bölümleri değişmez. Deneme için hazırlanmış önceki `../uml-arm64/` dizininden aynı sabitlenmiş kaynak sürümü, ayar parçası ve derleme bağımlılıkları kullanılır. Uygulamanın çekirdeğini bu dizindeki `build.sh` üretir.

## Kaynak ve derleme

[Linux 7.2-rc4 tabanlı ARM64 UML dalı](https://github.com/zalexdev/linux-um-arm64/tree/32e5e10b81d8882bdaf77b71e4106a941840c750) kullanıldı. Kaynak arşivinin SHA-256 değeri `b58657d80497bbae80277652f66350da9b73b6462146a5d9902bbb8db96e31c3`. Linux lisansı ve dosya bazında lisanslar için arşivdeki `COPYING` ile `LICENSES/` dosyalarına bakın. Değişiklikler `android-elf.patch`, `../rt9/n14.patch` ve `../rt9/n14_rx.h` içindedir. Tam çekirdek yapılandırması `production.config` dosyasındadır.

Debian 13 amd64 üzerinde Android NDK r27c, Bash, GCC, G++, GNU Make, binutils, Perl, Python 3, patch, dpkg, curl, ca-certificates, file, tar, gzip ve xz-utils gerekir. Boşluk içermeyen yollar ve her derleme için yeni bir dizin kullanın. Aşağıdaki komutlar proje kökünden çalışır.

```sh
export NDK=/opt/android-ndk-r27c
export UML9=/tmp/ikihat-uml9
export UML_CACHE=/tmp/ikihat-uml-cache
bash vm/uml9/build.sh "$UML9"
cmp vm/uml9/production.config "$UML9/out/.config"
```

Derleme iki iş parçacığı kullanır. Kaynakları önceden indirdiyseniz `uml.tar.gz` ile `vm/uml-arm64/build.sha256` listesindeki beş Debian paketini dosya adlarıyla `UML_CACHE` dizinine koyabilirsiniz. Betik sağlama toplamlarını denetler. Çıktılar `$UML9/libuml.so` ve `$UML9/libstub.so` dosyalarıdır. İkisi de Android API 30 hedefli, statik bağlanmış AArch64 çalıştırılabilir dosyalarıdır. Başlatıcı ve ARM64 ilk dosya sistemi sırasıyla `../launcher9/` ve `../armguest/` dizinlerinde üretilir.

## Çalışma sınırları

- Çekirdek 16 KiB konuk sayfaları kullanır. `android-elf.patch` kodu ve yazılabilir verileri ayrı yükleme bölgelerine yerleştirir. `check-elf.py` yükleme bölgelerinin 16 KiB uyumunu, kod izinlerini, yığını ve giriş adresini denetler.
- İletişim `vec0` aygıtında başlatıcının devrettiği özel bir Unix datagram soketi üzerinden yürür. USB/IP için yalnızca içe aktaran sanal ana denetleyici açıktır. Gerçek USB aygıtına erişim Android uygulamasına ve kullanıcının verdiği USB iznine bağlıdır.
- Hostfs, yönetim konsolu, sanal disk, çekirdek modülü yükleme, USB/IP dışa aktarma ve sanal test radyoları uygulama çekirdeğinde kapalıdır. RT2800USB, RT53xx, cfg80211, mac80211, AES, CCM, CMAC ve GCM yerleşiktir. İsteğe bağlı N14 alım birleştirmesi için `../rt9/` dizinine bakın.
- Başlatıcı ve konuk güvenilen uygulama kodudur. Android'in uygulama korumaları geçerlidir. Geçici bellek eşleme veya süreç kısıtları bazı telefonlarda başlatmayı engelleyebilir. Sanal ARM64 Linux testi Android SELinux ve uygulama süzgeçlerini kapsamıyor.

## Çevrimdışı başlatma testi

Önce `vm/uml-arm64/README.md` içindeki QEMU deneyini tamamlayın. `LAB` o deneyin çalışma dizinini göstermelidir. Başlatıcı ve konuk dosya sistemi için ilgili dizinlerdeki bağımlılıklar da gerekir.

```sh
export LAB=/tmp/ikihat-uml
export LAUNCH=/tmp/ikihat-launch/liblaunch.so
export ROOT_GZ=/tmp/ikihat-arm/root.gz
sh vm/launcher9/build.sh "$LAUNCH"
sh vm/armguest/build.sh /tmp/ikihat-arm
bash vm/uml9/smoke.sh /tmp/ikihat-uml-smoke
HT=1 AGG=1 bash vm/uml9/smoke.sh /tmp/ikihat-uml-flags
```

`smoke.sh` dış ağa bağlı olmayan bir ARM64 QEMU makinesinde başlatıcıyı UID 10001 ile çalıştırır. `host.c` yalnızca bu geçici makinede Android tarafını taklit eder. Test, konuk bağlantılarını doğrular, USB-N14 tanıtıcılarını ve ilk yazmaç okumalarını bellekte yanıtlar. Başarı için CTL, USB, DRIVER, WLAN, doğru yonga okumaları ve temiz kapanış gereklidir. Kayıtlar her testin `boot.log` dosyasına yazılır. Etkileşimsiz konsolda bir epoll uyarısı görülebilir. Bu deney gerçek radyoyu, indirme hızını veya donanımda alım birleştirmesini ölçmez.

`CPU=cortex-a76` değişkeni işlemci modelini seçer. `HOST_KERNEL` değişkeni başka bir AArch64 test çekirdeğinin tam yolunu alır. 16 KiB konak denemesinde [Debian 6.12.117 arm64-16k](https://deb.debian.org/debian/pool/main/l/linux-signed-arm64/linux-image-6.12.117+deb13-arm64-16k_6.12.117-1_arm64.deb) paketinden çıkarılan `boot/vmlinuz-6.12.117+deb13-arm64-16k` kullanıldı. Paket SHA-256 değeri `4fe3f7c1022422e398e81a3087bf1912f4978f4ccf2f8bbb504517142d9a11bb`.

## Ayrı sanal Wi-Fi testi

Aşağıdaki test ayrı bir çekirdek ve ilk dosya sistemi üretir. Test çıktıları APK'ya eklenmez. `test/radios.config` iki sanal radyo için mac80211_hwsim sürücüsünü etkinleştirir. `vm/armguest/test/build.py` erişim noktasını başlatmadan önce iki arayüzün de bu sürücüye ait olduğunu doğrular. Android USB aktarımı bu testte devre dışıdır.

```sh
bash vm/uml9/build.sh /tmp/ikihat-lab/test-build --test-radios
python3 -B vm/armguest/test/build.py --root /tmp/ikihat-arm/root --work /tmp/ikihat-test-ap
UML9=/tmp/ikihat-lab/test-build ROOT_GZ=/tmp/ikihat-test-ap/root.gz RADIO_TEST=1 \
    bash vm/uml9/smoke.sh /tmp/ikihat-radio-smoke
```

Test, sanal ağı 2437 MHz kanalında bulur ve WPA2 ile bağlanır. DHCP sonrasında READY, STATS ve yerel köprü yanıtlarını doğrular. Köprü üzerinden 16 adet 16 KiB gidiş dönüş ve 1 MiB kesintisiz alım bayt bayt karşılaştırılır.
