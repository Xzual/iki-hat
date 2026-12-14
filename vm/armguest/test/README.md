# ARM64 sanal Wi-Fi testi

Bu dizin yalnızca çevrimdışı test içindir. Uygulama paketine test
arşivini veya deneysel çekirdeği eklemeyin.

Önce normal `vm/armguest/build.sh` derlemesini tamamlayın. Ardından proje
kökünden ayrı test arşivini üretin.

```sh
python3 vm/armguest/test/build.py --root /tmp/armfs9/root --work /tmp/armfs9/test
```

Çıktı `/tmp/armfs9/test/root.gz` olur. Üretim dizini sadece okunur.
Betiğin çalıştığı geçici kopyada USB bağlantısı yerine iki sanal radyo
kullanılır. Çekirdek `vm/uml9/test/radios.config` ayarlarıyla derlenmelidir.
Başlatma betiği her iki arayüzün de `mac80211_hwsim` aygıtı olduğunu
doğrulamadan erişim noktasını çalıştırmaz.

Testte `wlan1` üzerinde yalnızca konuk içinde görülen `TestVirtual` adlı
WPA2 ağı oluşturulur. Erişim noktası 6. kanalı kullanır ve 192.168.201.1
adresinden DHCP hizmeti verir. İstemci `wlan0` ile tarama, WPA2 ve DHCP
adımlarını gerçekleştirir. `vm/uml9/test/wifi.h` içindeki test istemcisi
yerel B kanalı üzerinden veriyi doğrular. Bu kanal konuk ve uygulama
arasındadır. Bu test gerçek USB adaptörünün hızını ölçmez.

Sadece test arşivine eklenen Alpine paketlerinin imzaları ve veri özetleri
`vm/armguest/assemble.py` ile doğrulanır. `index.json` sürüm, derleme ve
özet bilgilerini içerir. Derleme tarifleri aşağıdadır.

* [hostapd](https://github.com/alpinelinux/aports/tree/f6e4cdf0245ddfb478e2b58905a7c5ab8bb34838/main/hostapd)
* [dnsmasq](https://github.com/alpinelinux/aports/tree/aa94dc017c99478480f5bac95a8cff1b0d4af9f0/main/dnsmasq)
