# İki Hat sanal makinesinin başlangıç dosya sistemi

Bu dizin yalnızca APK geliştirmek isteyenler içindir. Android kullanıcısının bu adımları yapması gerekmez.

## Yeniden oluşturma

Linux üzerinde Python 3.10 veya üstü, OpenSSL ve curl gerekir. Modülleri ve statik RISC-V programını önce hazırlayın. Aşağıdaki komutlar proje kökünden çalıştırılır.

```sh
(cd vm && GOOS=linux GOARCH=riscv64 CGO_ENABLED=0 go build -mod=vendor -trimpath -ldflags="-s -w" -o /tmp/linkagent linkagent.go vpn.go)
sh vm/guest/build.sh /tmp/guestfs /tmp/guestkernel/root /tmp/linkagent
```

Parametreler sırayla bu iş için ayrılmış çalışma dizini, sürücülerin bulunduğu kök dizin ve derlenmiş bağlantı programıdır. Çalışma dizininin `root` alt dizini her çalıştırmada yeniden oluşturulur. `root.gz` sıkıştırılmış newc dosyasıdır. Betik cihaz düğümlerini yalnızca arşivin içinde oluşturur. Bilgisayarda veya telefonda yönetici izni gerekmez.

## Ağ akışı

* 8.0 sürümünde `ikvsock=1` ile `/lib/load-vsock.sh` çalışır. İlk deneme, CID 2’deki tek uygulama portuna AF_VSOCK STREAM bağlantısı açar. Başarılıysa oturum anahtarıyla VCTL gönderilir. Yalnız başlangıçta destek bulunamazsa TCP ile CTL denenir. Sonraki USB ve DATA soketleri aynı taşıma yolunda kalır. USB için ayrılan dosya tanıtıcısı çekirdeğe bloklayan kipte devredilir.

* `init` sanal Linux dosya sistemlerini bağlar ve çekirdek modüllerini yükler.
* `eth0` arayüzü 10.245.77.2/24 adresinde yalnızca uygulama içindeki 10.245.77.1 köprüsü için kullanılır. Bu arayüzün varsayılan rotası yoktur. Başlatma sırasında yalnızca bu arayüzde MTU 4000 denenir. Desteklenmiyorsa sürücünün varsayılan değeri korunur.
* Kullanıcı hız testini çalıştırdığında yerel B kanalı 16 adet 16 KiB bloğu geri gönderir. İstemciden 0x53 komutu gelirse 64 adet 16 KiB blok aktarır. Her bloğun ilk baytı sıra numarasıdır. Bu ölçümde kablosuz ağa veri gönderilmez.
* Bağlantı programı sanal USB denetleyicisine adaptörü bağlar. Wifi sürücüsü `wlan0` arayüzünü oluşturduğunda, WPA2 yapılandırması sanal bellekte geçici olarak tutulur.
* `online` kablosuz istemciyi ön planda başlatır. Bağlantı programı geçici yapılandırmayı siler, yerel denetim kanalından olaylara abone olur ve seçilen ağı etkinleştirir. DHCP ile IPv4 adresi alındığında `set-lease` yalnızca `wlan0` için varsayılan rotayı ve DNS adreslerini uygular.
* S komutu yalnızca kullanıcı USB performans testini başlattığında, ölçüm öncesi ve sonrasında yerel DATA kanalı üzerinden sayaçları döndürür. nl80211 sürücü bilgileri, wlan0 bayt sayaçları ve /proc/stat işlemci zamanları kullanılır. Eksik değerler -1 olur. Ağ adı, cihaz adresi ve parola gönderilmez.
* 7.5 ile gelen isteğe bağlı `X` alanları wlan0 ve sanal Ethernet alım hatalarını, ağ kuyruğu ve TCP sayaçlarını, kesme sürelerini, sanal işlemci sayısını ve çekirdek başına işlemci zamanlarını içerir. TCP sayaçları konuk sistem genelindedir ve yerel köprüyü de kapsar. Sürücünün alımda attığı çerçeve sayısından internet bağlantısının paket kaybı hesaplanamaz.
* 7.6 sürümünde `S` yanıtında geçerli bir kanal ölçümü varsa `Y` sonrasında frekans (MHz), etkin süre ve meşgul süre (ms) gönderilir. Yalnızca etkin birincil kanalın ölçümü kabul edilir. Uygulama kanal ve süre denetimlerini geçmeyen farkları göstermez.
* İsteğe bağlı `ikht=1` açılış ayarı, geçici WPA2 profilinde 802.11n için tek uzamsal akışa izin veren bir ht_mcs maskesi kullanır. Normal başlangıçta bu alan bulunmaz. Ayar parolaya veya kayıtlı erişim anahtarına eklenmez.
* Başlatma betiği bir terminal veya uzak erişim servisi açmaz.

## Kaynaklar

İkili dosyalar Alpine Linux v3.22 riscv64 dağıtımından alınır. `index.json` paket sürümlerini ve dağıtımın kontrol verisi özetlerini içerir. `assemble.py` Alpine imzasını, kontrol verisinin özetini ve imzalı SHA-256 veri özetini doğrular. Ralink ürün yazılımının SHA-256 özeti ayrıca sabitlenmiştir. Açılış sırasında paket indirilmez.

`SOURCES.txt` indirme adreslerini, SHA-256 özetlerini ve paket derleme tariflerinin bağlantılarını listeler. `upstream` altında GPL ve LGPL kapsamında kullanılan paketlerin kaynakları, ilgili dağıtım yamaları ve yapılandırmaları bulunur. Kaynak arşivleri Alpine dağıtımının https://distfiles.alpinelinux.org/distfiles/v3.22/ dizininden dosya adıyla alınmış ve ilgili APKBUILD içindeki SHA-512 değeriyle doğrulanmıştır. OpenSSL kaynakları için ilgili APKBUILD adresini kullanabilirsiniz. `licenses` klasörü dağıtılan ürün yazılımı dahil üçüncü taraf lisanslarını içerir. Çekirdek, sanal makine ve bağlantı programının kaynaklarına üst dizinden erişilir.

## Ağ seçimi

Kullanıcı liste istediğinde bağlantı programı, USB adaptörüne ait `wlan0` arayüzünde geçici bir wpa_supplicant istemcisi açar. Yerel UNIX denetim kanalı ile alınan ağ listesini sinyal gücüne göre sıralar. Android’e yalnızca ağ adı, sinyal seviyesi, frekans ve güvenlik türü gönderilir. Aynı ad ve güvenlik türündeki ağlardan sinyali en güçlü olan görünür. Ağ adları özgün baytları korunarak onaltılık biçimde aktarılır. Gizli bir ağın adı elle girilebilir. Elle bağlantı için listeleme zorunlu değildir. İstemci tarama sonunda kapatılır. Bağlantı için WPA2-PSK ve CCMP gerekir.

## Bağlantı kesildiğinde

Bağlantı programı her saniye WPA2 bağlantısını, taşıyıcıyı, DHCP adresini, varsayılan rotayı ve DNS yapılandırmasını kontrol eder. Bu denetim internete test trafiği göndermez. `READY` ilk geçerli yapılandırmayı bildirir. `DOWN` sinyal veya adres kaybını gösterir. Eski tünel ve aktarım soketleri kapanır, aynı oturumda yalnızca seçilen ağa yeniden bağlanılır. Yeni bir DHCP yanıtından ve ağ ayarlarının doğrulanmasından sonra `RESTORED` gönderilir. Kesilmiş bir TCP aktarımının kaldığı yerden sürmesi ayrıca uygulamanın desteğine bağlıdır.

Kablosuz istemci olağan bağlantı kurma işlemini yürütür. Bağlantı programı yeni denemeleri 5, 15, 30 ve ardından 60 saniyelik aralıklarla tetikler. Devam eden WPA2 el sıkışmasını kesmez. WPA2 istemcisi yanlış anahtar bildirdiğinde `BADKEY` gönderilir ve konuk oturumu kapanır. İlk bağlantıda 90 saniyelik bir üst süre uygulanır. Fiziksel USB çıkarıldığında yeniden bağlanma işlemini Android tarafı yönetir.

## Testler

* `vm/guest/linkagent_test.go` dosyasını geçici olarak `vm` dizinine kopyalayın. O dizinde `go test -mod=vendor -v linkagent.go vpn.go linkagent_test.go` ile ağ adı, güvenlik, zamanlama ve olay ayrıştırma testlerini çalıştırın.
* Proje kökünde `python3 tests/guest_reconnect_test.py` komutu sanal erişim noktasını kapatıp açar. Eski tünelin kapandığını, DHCP yanıtının yenilendiğini ve yeni tünelin DNS trafiği taşıdığını doğrular. Ayrı bir oturumda yanlış parola yanıtını sınar. Testte USB erişimi yerine sanal radyolar kullanılır.
