# İki Hat için RVVM ve OpenSBI

Kaynak tabanı https://github.com/LekKit/RVVM, staging anlık görüntüsü. Arşivde değişiklikler uygulanmış durumdadır. Ana program GPLv3+, bileşenler kendi dosyalarında belirtildiği şekilde MPL 2.0 veya diğer lisanslara tabidir. Lisanslar LICENSE-GPL ve LICENSE-MPL dosyalarında.

İki Hat değişiklikleri (13 Aralık 2026) updates.patch dosyasında. /chosen düğümüne ilk RAM diskinin konumunu ekledik. Bu disk kullanıldığında yeniden başlatma isteği sanal makineyi kapatır. Yazılımsal Ethernet yalnızca 10.245.77.2 adresinden 10.245.77.1 adresinin tek bir TCP portuna gönderilen paketleri 127.0.0.1 üzerindeki aynı porta yönlendirir. Bu port en az 1024 olmalıdır. Cihazın Wi-Fi ağına misafir sistemin sanal Ethernet yolu üzerinden erişilemez. Linux misafirinin kendi kablosuz bağlantısı için rt2800usb sürücüsü ve gerçek USB adaptörü gerekir.

7.3 sürümünde sanal Ethernet bağlantısında konuk sistem uygun MSS değerini duyurursa TCP veri parçaları en fazla 3960 bayt olabilir. Eski konukta 1460 bayt kullanılır. Kaynak ve updates.patch bu değişikliği içerir. Yama zaten uygulanmıştır.

7.4 sürümünde adres çeviri önbelleği ve karşılık gelen JIT önbellek tablosu işlemci başına 512 girdiye çıkarılmıştır. Sanal işlemci sayısı ve RAM aynı kalır.

7.5 sürümünde ARM64 kod üreticisi tamsayı yükleme ve saklama işlemlerinde sanal adres çevirisi için gereken komutları azaltır. Sayfa sınırını aşan işlemlerde denetimli yol korunur. Varsayılan tek sanal işlemcidir. İki işlemci seçilirse Android başlatıcı bir sonraki oturumda `-smp 2` kullanır.

Proje kökünden `python3 tests/rvjit/guard.py /path/to/rvvm /path/to/fw.bin /path/to/Image /path/to/root.gz` ile hizalı, hizasız, iki sayfaya yayılan ve erişim izni olmayan bellek işlemlerini doğrulayabilirsiniz. CLANG değişkenine RISC-V hedefi ve LLD desteği bulunan clang yolunu verin.

7.6, Linux ve Android’de başsız konuk RAM diskiyle başlatılan sanal makinede aygıt döngüsünü 60 Hz’de tutar. Yük altındaki sanal çekirdekler için zamanlayıcılar 0,5–2 ms aralıklı ek denetimler alır. Kesme bekleyen çekirdekler kendi zamanlayıcılarıyla uyanır. Yalnızca yerel karşılaştırma için `-timer60` eski davranışı geri getirir. `tests/timer/timer_test.py` içindeki ölçüm 48 adet 1 ms uyku isteğiyle çalışır. Yük altındaki ortanca bekleme burada x86-64 üzerinde 16,66 ms’den 1,09 ms’ye, QEMU ile çalıştırılan statik ARM64 deneme yapısında 16,51 ms’den 1,81 ms’ye indi. Bu veriler Galaxy A15 üzerindeki indirme hızını göstermez.

8.0, Linux ve Android üzerinde `-ihvsock -hostport PORT` ile etkinleşen virtio-mmio v2 STREAM aygıtı ekler. Konuk CID 3, hedef CID 2, port 1024–65535 aralığında uygulamanın seçtiği tek geçici porttur. Aygıt gelen bağlantı dinlemez. Yalnız 127.0.0.1 üzerindeki bu porta gider. En çok 96 bağlantı ve her biri için gerektiğinde ayrılan 256 KiB kuyruk kullanır. `-ihvsock` yoksa klasik köprü aynı şekilde çalışır. Konuk tarafındaki seçenek `ikvsock=1` olarak ayarlanır.

Linux x86-64 üzerinde GNU Make, GCC ve Android NDK r27c ile bu dizinde çalıştırın.

```sh
sh build.sh
cp release.linux.x86_64/rvvm_x86_64 rvvm
NDK=/opt/android-ndk-r27c sh build.sh android
cp release.android.arm64/rvvm_arm64 libguest.so
```

libguest.so, APK içindeki lib/arm64-v8a dizinine yerleştirilen bağımsız bir PIE çalıştırılabilir dosyasıdır. Android uygulama korumaları geçerlidir. Android yapısında ek masaüstü seccomp katmanı kapalıdır. Her iki sürümde de yalnızca başsız RV64 çalışır.

## OpenSBI 1.6

Özgün Debian 1.6-1 paketinden alınan fw_jump.bin için OpenSBI-copyright.txt ve GPL-2.txt dosyalarına bakın. Debian kaynak arşivleri ve paketleme yamaları opensbi dizininde.

```sh
curl -fsSL https://deb.debian.org/debian/pool/main/o/opensbi/opensbi_1.6-1_all.deb -o opensbi.deb
echo 'dc4a43bd21a0ca11771ed8b19ee6fa8476d1d0f4976bd0b27c0357c699d27e1e  opensbi.deb' | sha256sum -c -
dpkg-deb -x opensbi.deb fw
cp fw/usr/lib/riscv64-linux-gnu/opensbi/generic/fw_jump.bin fw.bin
echo 'fef40f6ab4ba237328178f02afbb30e4053b548b637f25384ff399ed3e5551e0  fw.bin' | sha256sum -c -
```

## Yerel test

```sh
python3 smoke.py ./rvvm fw.bin /path/to/Image /path/to/root.gz
```

Bu test Linux x86-64 üzerinde sanal makinenin açılmasını, kimlik kodunu, kontrol ve USB kanallarını, çekirdeğin ilk USB aygıt tanımlayıcısı isteğini doğrular. Bu aşamada sanal makine kapanır. Fiziksel USB adaptörüne veri göndermez. Gerçek Android süreci, Wi-Fi bağlantısı ve indirme hızı bu testin kapsamı dışındadır.
