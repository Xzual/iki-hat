# İki Hat 8.0 deneysel sürümünün test sonuçları

Bu ölçümler Linux x86-64 üzerinde çalışan sanal bir sistemden elde edildi. Fiziksel USB-N14, Galaxy A15, Turkcell ya da Türk Telekom hattı kullanılmadı. Testler telefonun gerçek hızını, güç tüketimini ve ısınmasını öngörmez.

## Klasik ve doğrudan köprü

Her sütun sekiz örneğin ortanca değerini MB/sn olarak verir. Her test ailesinde sırasıyla klasik, doğrudan, doğrudan ve klasik köprüyle başlatılan dört oturum kullanıldı. Her açılışta bir ısınma turu dışarıda bırakıldı. Her iki köprü için aynı son sürüm konuk sistemi ve aynı RVVM çalıştırıcısı kullanıldı. Diğer derlemeler bitirildikten sonra ölçümler sırayla yapıldı. Kısa süreli işlemci yükleri ve sanal radyo zamanlaması sonuçları etkileyebilir.

| Test | Klasik | Doğrudan |
|---|---:|---:|
| Sanal USB, dörderli yanıt | 13,74 | 16,41 |
| Sanal USB, tekli yanıt | 15,57 | 18,87 |
| Yerel gidiş dönüş | 25,24 | 35,82 |
| Yerel kesintisiz alım | 57,54 | 123,13 |
| Sanal Wi-Fi indirme | 3,98 | 3,89 |
| Sanal Wi-Fi yükleme | 3,44 | 3,40 |
| Sanal Wi-Fi üzerinden VPN indirme | 2,41 | 2,28 |

Yerel aktarımda doğrudan köprü daha yüksek değer verdi. Sanal Wi-Fi indirme, yükleme ve VPN indirme ortancalarında ise klasik köprü biraz öndeydi. Aynı köprüyle tekrarlanan oturumlarda sonuçlar değişti. Bu örnekler tek başına fiziksel adaptörde hız kazanımı veya kaybı kanıtlamaz.

İlk iki satır, USB/IP yanıtlarının sırasını ve içeriğini denetleyen yapay bir toplu alım aygıtını ölçer. Her açılışta 51.118.080 bayt doğrulandı. USB kuyruğu 128 istek, veri boyutu 1.536 bayt ve alım sınırı 3.860 bayttı. Bu iki testte kablosuz radyo veya Android USB donanımı yoktur.

Diğer satırlarda tek sanal çekirdek, aynı başlangıç dosyaları ve yalıtılmış bir sanal WPA2 erişim noktası kullanıldı. Yerel gidiş dönüş testi 16 kez 16 KiB yollayıp geri bekler. Kesintisiz alımda 1 MiB veri denetlenir. Sanal Wi-Fi testleri ayrı bir ağ ad alanındaki test sunucusuyla 1 MiB veri aktarır. İndirilen içerik, yüklenen içerik ve wlan0 sayaçları kontrol edilir. Sanal Wi-Fi testinde fiziksel Ralink sürücüsünün radyo yolu bulunmaz. Her satır kendi başına yorumlanmalıdır. Birleştirilmiş internet hızı ölçülmedi.

## Tekrarlama

Projedeki README adımlarından sonra, test paketlerinin önceden indirilmiş olduğu dizini CACHE ile belirt.

```sh
for n in 4 1; do
  for mode in tcp vsock vsock tcp; do
    set --
    if [ "$mode" = vsock ]; then set -- --vsock; fi
    python3 -B tests/usbbench/run.py --frames 8192 --rounds 4 --limit 3860 --bundle "$n" "$@"
  done
done
python3 -B tests/guest_transport_test.py --cache "$CACHE" --mode both --boots 2 --trials 4
```

## İşlev ve güvenilirlik

- Android 15 ve 17 için Robolectric arayüz testleri geçti. Önerilen ayarlar, kaydedilen seçimler, etkin köprü ve yedek köprü durumları kontrol edildi.
- ARM64 çalıştırıcısının statik test sürümü QEMU üzerinde sanal USB-N14 aygıtını tanıdı. RT5392 ve RF5372 belirlendi, wlan0 oluştu. APK’da NDK ile derlenen dinamik çalıştırıcı bulunur.
- Tek çekirdek ve Standart, çift çekirdek ve Uyumluluk seçenekleriyle sanal WPA2, DHCP, DNS ve TLS üzerinden 262.144 baytlık dosya indirme testi geçti. Yerel köprü testi her denemede veriyi doğruladı.
- Sanal erişim noktası kapatılıp açıldığında eski VPN bağlantısının kapanışı, yeni oturum ve yanlış parola davranışı kontrol edildi. Yeni köprüyle 16 VPN oturumunda 64 TCP ve 128 UDP işlemi sınandı.
- Bellek sınırları, virtio kuyrukları, bağlantı reddi, akış denetimi, kısmi kapanış ve 1 MiB geri basınç testi ASan ve UBSan ile geçti.
- APK v3 imzası, 16 KiB hizalaması ve içindeki bileşenler doğrulandı. İmza sertifikası ve izin listesi 7.6 ile aynıdır.

APK SHA-256 `29a36a1fb3086171c8742731044ee1388226d51a2c33f455da46c8ac9a01b918`
