# Telefon Wi-Fi hattı

Bu dizindeki yerel bileşen, İki Hat'ın seçilen uygulamalar için hazırladığı IPv4 paketlerini Android'in belirli bir Wi-Fi ağına taşır. Java tarafı katılacak uygulamaları ve Wi-Fi ağını seçer. Telefonun varsayılan ağına kendiliğinden geçiş yapılmaz.

## Derleme ve doğrulama

Linux x86-64, Go 1.24.6 ve Android NDK r27c kullanıldı. Derleme üst dizindeki go.mod ve vendor kaynaklarıyla çevrimdışı yapılabilir. Go ve bağımlılık lisansları ana projenin licenses dizininde bulunur. Aşağıdaki komutlar vm/phone dizininde çalıştırılır.

```sh
export GO=/opt/go/bin/go
export NDK=/opt/android-ndk-r27c
export JAVA_HOME=/opt/jdk-17
./build.sh /tmp/vm/libphone.so
"$GO" test -mod=vendor -race -count=8 -timeout=60s .
./test-jni.sh
```

APK içindeki konum lib/arm64-v8a/libphone.so. Derleme betiği API 29 hedefiyle çalışan 64 bit ARM kitaplığının ELF segmentlerini, JNI giriş noktasını ve android_setsocknetwork bağımlılığını denetler.

## Çalışma şekli

- Arka plan iş parçacığı, akış türündeki yerel soket çiftinin ayrılmış dosya tanımlayıcısını PhoneStack.run metoduna devreder. Metot çağrısından sonra Java bu tanımlayıcıyı tekrar kapatmamalıdır. Karşı uç kapatılınca açık akışlar ve bekleyen bağlantılar sonlandırılır.
- Hazır yanıtı ASCII biçiminde OK ve tek satır sonudur. İki yönde de önce iki baytlık ağ sıralı uzunluk, ardından en fazla 1400 baytlık IPv4 paketi taşınır.
- Her TCP veya UDP soketi bağlantı kurulmadan önce Android ağ tanıtıcısıyla eşleştirilir. 192.0.2.53 üzerindeki 53 numaralı port için hedef, verilen Wi-Fi ağının IPv4 DNS sunucusudur. DNS adı çözümleme için başka bir yol kullanılmaz.
- Testler yerel sunucularla IPv4 paket alışverişini, iki yönlü TCP bağlantısını, DNS hedefinin değiştirilmesini, başarısız ağ bağlamasını ve oturum sonlandırmayı sınar. JNI testi Linux JDK, C derleyicisi ve Python 3 gerektirir. Bu test Android API çağrısını taklit eder. Gerçek Android Wi-Fi ağına bağlanmayı veya VPN izinlerini doğrulamaz.
