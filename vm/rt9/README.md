# USB-N14 için isteğe bağlı USB alım birleştirmesi

Bu değişiklik İki Hat içindeki Linux konuğuna aittir. Android çekirdeğine modül yüklemez. Donanım yazılımı, radyo gücü, kanal, şifreleme ve gönderim yolu değiştirilmez. Cihazın USB veri yoluna birden çok alım kaydı göndermesi ile kablosuz ağdaki 802.11 A-MPDU farklı işlemlerdir. Daha az USB isteği ve konuk geçişi, gerçek indirmede daha yüksek hız garantisi vermez.

## Etkinleştirme ve geri dönüş

- Varsayılan kapalıdır. Dahili sürücü için Linux komut satırında `rt2800usb.n14_rxagg=1` kullanılır. Modüllü konukta değiştirilmiş `rt2x00lib.ko` önce ve değiştirilmiş `rt2800usb.ko` normal bağımlılıklarından sonra `n14_rxagg=1` ile yüklenir. İki modül birlikte kullanılmalıdır. Yeni GPL sembolü, değiştirilmiş USB sürücüsünün eski alıcıyla yüklenmesini engeller.
- Yalnızca USB kimliği `0b05:17e8`, MAC türü RT5392, 16 bayt RXWI, yüksek hızlı USB ve son toplu giriş uç noktası 512 bayt eşleşince yeni kuyruk kullanılır. İstek sayısı 64, her istek 16.384 bayttır. Standart kuyruk 128 adet 3.860 baytlık istek kullanır.
- `/sys/module/rt2800usb/parameters/n14_rxagg` isteği gösterir. `n14_rx_active` tek adaptörlü konukta radyo açıldıktan sonra USB_DMA_CFG içindeki etkinleştirme, sınır ve zaman aşımı alanlarının beklendiği gibi okunabildiğini gösterir. Her iki değer de Y veya N olur. Gerçek birleştirmeyi, bir USB yanıtında birden fazla geçerli kayıt gözlenmesi doğrular.
- Sorun halinde seçeneği kapatarak konuk oturumunu sonlandırıp yeniden oluştur. Parametre çalışma sırasında yazılamaz. RISC-V konuğunda özgün imzalı Debian modülleri korunur.

## Boyutlar ve hata davranışı

Alıcı, önce tüm aktarımı gerçek URB uzunluğu üzerinden doğrular. RXINFO içindeki düşük baytı önce gelen DMA uzunluğu 28–3840 bayt olmalı ve dördün katı olmalıdır. RXINFO ve RXD bu uzunluğa dahil değildir. RXWI içindeki MPDU uzunluğu, 16 bayt RXWI ve varsa iki bayt L2 dolgusu çıkarıldıktan sonra kalan alana sığmalıdır. Sonda dört bayt USB dolgusu olabilir. Bir aktarımda en fazla 128 kayıt kabul edilir. Geçersiz uzunluk tüm aktarımı düşürür. Geçerli her kayıt için ayrı doğrusal skb üretilir. Bellek ayrılamazsa sıradaki ve kalan kayıtlar atılır. Tampon, sıradan sürücü yolunda bir kez tekrar gönderilir. Ek kod veri içeriğini günlüğe yazmaz.

USB_DMA_CFG zaman aşımı alanı Linux ile aynı değer olan 128'de kalır. Limit alanı 8'dir. Linux rt2800.h alan açıklamasında birim 256 bayttır. Eski sürücünün açıklamalarında 256 ve 1024 bayt birimleri bulunur. İki yorumda da nominal sınır ile son bir tam kayıt 16 KiB'nin altında kalır. Belgelerdeki 33 ns zaman birimi, cihazdaki toplam USB ve yazılım gecikmesi için üst sınır vermez.

Kaynaklar

- [Linux 6.12.117 rt2800usb](https://github.com/gregkh/linux/blob/v6.12.117/drivers/net/wireless/ralink/rt2x00/rt2800usb.c#L296-L317) ve [USB_DMA_CFG](https://github.com/gregkh/linux/blob/v6.12.117/drivers/net/wireless/ralink/rt2x00/rt2800.h#L529-L550)
- [Ralink sürücüsündeki sınır ve zaman aşımı](https://github.com/nspierbundel/amlogic-common/blob/2f6c457882ce103c0ae853187bdbbd0a2fe87bc9/drivers/amlogic/wifi/rt5370/MODULE/common/cmm_mac_usb.c#L1448-L1460) ve [alan tanımları](https://github.com/nspierbundel/amlogic-common/blob/2f6c457882ce103c0ae853187bdbbd0a2fe87bc9/drivers/amlogic/wifi/rt5370/MODULE/include/chip/rtmp_mac.h#L674-L696)
- [FreeBSD run alım kaydı sınırları](https://github.com/freebsd/freebsd-src/blob/main/sys/dev/usb/wlan/if_run.c#L3105-L3130) ve [zaman aşımı](https://github.com/freebsd/freebsd-src/blob/main/sys/dev/usb/wlan/if_run.c#L6072-L6074)

## Derleme, doğrulama ve lisans

RISC-V konuk modülleri için x86-64 Linux üzerinde POSIX kabuğu, GNU Make, dpkg-deb, tar, xz, patch, awk, sed ve sha256sum gerekir. `sources.list` dosyasındaki Debian kaynak ve araç paketlerini aynı dizine, dosya adlarını koruyarak yerleştir. Arşiv sürümleri ana aynadan kaldırılmışsa [Debian Snapshot](https://snapshot.debian.org/) kullanılabilir. Derleme çevrimdışıdır. `inputs.sha256` kaynak ve araç dosyalarını sabitler. Linux kaynağı 6.12.117, konuk başlıkları Debian 6.12.117-1 sürümüdür.

```sh
sh build-rv.sh /path/to/debian-inputs /path/to/output
here=$PWD
(cd /path/to/output && sha256sum -c "$here/modules.sha256")
sh test.sh
CC=cc CFLAGS='-fsanitize=address,undefined -fno-omit-frame-pointer -no-pie' sh test.sh
```

Kbuild iki değiştirilmiş modülü üretir ve dışa aktarılan 47 eski kitaplık sembolünün ABI sürümlerini denetler. Ayrı hata ayıklama bilgileri ve BTF dahil edilmez. Modüller imzasızdır. Bu konuk yapılandırmasında zorunlu imza denetimi etkin değildir. Betik çekirdek güvenlik ayarı değiştirmez. ARM64 UML için temiz Linux 7.2-rc4 ağacına `sh apply.sh /path/to/linux` komutuyla bir kez uygulanır. UML derlemesi bu adımı zaten içeriyorsa tekrar uygulama.

C testi, çekirdekte kullanılan ayrıştırıcıyı ve yamadaki gerçek bölme işlevini sahte bir skb ayırıcıyla çalıştırır. Geçerli sıra, bağımsız kopyalar, bellek yetersizliği, kesik kayıtlar, tüm 65.536 DMA uzunluk değeri, hatalı son kayıt ve sınırlara bakar. Bu test fiziksel alıcıya erişmez.

Yama değiştirdiği Linux dosyalarının lisanslarını korur. Eklenen kaynaklar GPL-2.0-or-later kapsamındadır. GPLv2 metni ve Debian telif bildirimleri `../kernel/GPL-2.txt` ve `../kernel/COPYRIGHT` dosyalarındadır. İlgili kaynak kod, özgün Linux kaynak arşivi, `n14.patch`, `n14_rx.h` ve buradaki derleme betiklerinden oluşur.
