# İki Hat 10.0 • Deneysel Android sürümü

Galaxy A15 SM-A155F ve ASUS USB-N14 (0b05:17e8) için hazırlandı. Root veya bilgisayar gerektirmez. Uygulama ARM64 Android 10 ve üzerini, yeni ARM64 Linux profilleri Android 11 ve üzerini destekler. Android’in kendi izinleri ve süreç kısıtları geçerlidir. 10.0 gerçek A15’te ölçülmedi. Hız, kararlılık ve pil tüketimi cihaza göre değişebilir.

## 10.0 ile kullanım

- Sağ üstteki dişliden **Tema** ayarına gir. Varsayılan **Sistemi izle** seçeneğidir. İstersen **Açık** veya **Koyu** seç. Açık bir form varken otomatik değişim ertelenebilir. **Pil tasarrufu** ekran hareketlerini azaltır. Sanal işlemci veya sürücü ayarlarını değiştirmez.
- Hız paneli yerel VPN’in indirme hızını gösterir. Telefon yeşil, USB mor çizgidir. Panele dokunarak **Veri kullanımı** ekranını aç. Bugün ve bu ay için uygulama bazında yaklaşık indirme ve yükleme toplamlarını görebilirsin. Android’in eşleştiremediği trafik **Diğer** altında toplanır. Doğrudan dosya aktarımları ve operatörün faturalandırma ölçümleri kapsam dışıdır. Sayaçlar cihazda tutulur. **Sıfırla** ile temizleyebilirsin. Sayaç anahtarındaki değişiklik bir sonraki VPN oturumunda uygulanır.
- **Ayarlar → USB takılınca son kayıtlı ağa bağlan** isteğe bağlıdır. USB cihazı ilk görüldüğünde, uygulama öne geldiğinde ve kayıtlı ağ varsa bağlantıyı dener. Android izin isteyebilir. VPN kendiliğinden açılmaz.
- **Ayarlar → Hızlı ayarlara ekle** Android 13 ve üzerinde sistem onayını açar. Daha eski sürümlerde Android hızlı ayarlarını düzenleyerek düğmeyi ekle. Ana ekranın boş bir yerine basılı tutup **Widget’lar → İki Hat VPN** seç. Her ikisi de yalnızca onaylanmış kayıtlı seçimi başlatır. Hat veya onay eksikse İki Hat açılır.
- **Uygulamalar** listesinde kayıtlı uygulamanın yanından hat seçebilirsin. **Tüm uygulamalar** açıkken doğrudan ana ekrandan hat seç. Çalışan VPN’de onay verirsen VPN yeniden başlar. Mevcut bağlantılar kesilebilir ve Android geçici olarak varsayılan ağını kullanabilir.
- İndirme için **Telefon**, **USB** veya **Çift hat** seç. Ethernet ve diğer seçenekler **Diğer hatlar** altında. Kesilen uygun tek hatlı bir doğrudan indirmeyi sürdürmek için aynı HTTPS adresini yeniden gir. Sunucunun güçlü ETag, boyut ve aralık desteği gerekir. Tarayıcı indirmeleri, sorgulu veya yönlendirilmiş adresler ve gizli yanıtlar kapsam dışı. Aynı anda en fazla üç kısmi kayıt tutulur. Android önbelleği temizleyebilir. 24 saati geçen kayıtlar sonraki uygun indirmede temizlenir. İptal, o indirmeye ait yarım dosyayı siler. Tümünü silmek için **Dosyalar → Aktarım geçmişi → Yarım dosyaları sil** seç.

9.1 sürümünde büyük çift hat indirmelerinde parça boyutu dosyaya göre 1–8 MiB arasında değişir. Küçük okumalar yazmadan önce gruplanır. VPN için vendordaki tun2socks iobased/endpoint.go yerel olarak değiştirildi. Her yön kendi paket tamponunu tekrar kullanır. 30 MB dosya denemesi tek USB hattında Cloudflare üzerinden indirme ve dosyaya yazmayı ölçer. VPN üzerinden geçen başka uygulamaları ölçmez.

## USB Wi-Fi hızını dene

1. Aktarım tamamlandığında VPN’i durdur. Uygulamayı kaldırmadan **IkiHat-10.apk** dosyasını aç ve **Güncelle** seçeneğini kullan. Önceki kayıtlar korunur.
2. **Ayarlar → USB performansı** ekranının en üstündeki **8.0 uyumlu** düğmesine dokun. **ARM64 + toplu alım** seç. İlk açılışta eski sürücü seçilidir. Deneysel ayarları tek tek de deneyebilirsin.
3. İlk denemede **Uyumluluk modu** kapalı kalsın. USB Wi-Fi zaten bağlıysa bağlantıyı kesip aynı ağa yeniden bağlan. Seçenekler yeni oturumda uygulanır.
4. **Etkin** satırını kontrol et. Başlatma sırasında ARM64 açılamazsa uygulama, USB işlemlerine veya ağ parolasına geçmeden önce yeni oturum anahtarıyla yedek sistemi dener. Toplu alım seçiliyse yedekte de denenir. Başlatma sonrası bir sorun olursa elle **8.0 uyumlu** profiline dönüp USB bağlantısını yenile. Parola reddedilirse otomatik profil değişimi yapılmaz.
5. VPN ve diğer aktarımlar kapalıyken **Testi başlat · 6 MB** düğmesini kullan. **Test ayrıntıları → Raporu kopyala** ile raporu sakla. Tek bağlantı ve dört bağlantı toplamını aynı koşullardaki diğer testlerle karşılaştır.
6. Gerekirse yalnız **ARM64** veya yalnız **Toplu alım** seçerek tekrarla. Karşılaştırma boyunca modem, sinyal koşulları ve uyumluluk ayarı aynı kalsın.

| Profil | Linux ve köprü | USB-N14 sürücüsü |
|---|---|---|
| 8.0 uyumlu | RISC-V, doğrudan veya klasik | Özgün Debian modülleri |
| Toplu alım | RISC-V, doğrudan veya klasik | Yeni toplu alım sürücüsü |
| ARM64 | ARM64 UML, vec0 | Toplu alım kapalı |
| ARM64 + toplu alım | ARM64 UML, vec0 | Toplu alım istenir |

ARM64 profilleri Android uygulamasının kendi yetkileriyle çalışan User-Mode Linux kullanır. Android çekirdeği ve modem yazılımı değişmez. Özel bir sanal ağ bağlantısı yalnız uygulamanın seçtiği yerel porta ulaşır. Tek sanal işlemci kullanılır. RISC-V için belirlenen çekirdek ve doğrudan köprü tercihleri yedek yol için korunur.

Toplu alım yalnız desteklenen USB-N14 donanımında açılır. Yeni sürücü 64 adet 16 KiB okuma isteği kullanır. Bir aktarım içindeki çerçeveleri önce bütünüyle denetler, sonra sırayla Linux ağına iletir. **İstenen / donanım ayarı** sürücüdeki isteği ve aygıt kayıtlarından okunan değeri gösterir. Gerçekten çoklu çerçeve gelip gelmediğini USB sayaçları gösterir. TCP sıra dışı kuyruk sayısı, başka bir veriyi bekleyen segmentlere ait sistem sayacıdır. İnternetteki kayıp oranını veya nedenini tek başına göstermez. Klasik ve ARM64 köprüleri yerel TCP trafiği de oluşturur.

**Yerel köprüyü ölç** üç ayrı denemenin ortanca hızını gösterir. İnternet kullanmaz. Son çevrimiçi testlerin özeti profil başına ayrı saklanır. Ağ adı ve parola bu özete eklenmez.

**Uyumluluk modu** USB Wi-Fi’nin 802.11n hız seçeneklerini tek uzamsal akışla sınırlar (MCS 0–7). Bazı modemlerde ve konumlarda daha kararlı olabilir, bazı durumlarda azami hız düşebilir. Bu seçenek telefon Wi-Fi’sini, anten gücünü, WPA2 ayarlarını, indirme bağlantı sayısını veya VPN kapsamını değiştirmez. Varsayılan Standart modda adaptörün desteklediği tüm hızlar kullanılabilir.

**Sanal işlemci** için varsayılan tek çekirdektir. İki çekirdek pil tüketimini artırabilir. Daha önce seçtiğin ayar korunur. Başlatmanın ilk aşamasında iki çekirdek açılamazsa uygulama tek çekirdekle yeniden dener. Ekranda etkin ayar gösterilir.

**Son testler** bölümünde her profil ve uygulanabilir köprü için ayrı birer sonuç saklanır. İlk sütun tek bağlantı, ikincisi dört bağlantının toplamıdır. Yalnız VPN ve uygulama içi aktarımlar kapalıyken tamamlanan geçerli internet ölçümleri kaydedilir. Bunlar geçmişteki hızları karşılaştırmak içindir. Ağ adı, parola ve cihaz bilgisi içermez. Bağlantı değişirse testi yenile.

## 7.6’da USB ve zamanlama değişiklikleri

Ralink gönderim durumu okunurken yeni toplu USB alım ve gönderim istekleri işlenebilir. Durum okumaları sürücünün istediği sırayla birer kez yapılır. Android’in okuması bitmeden yeni bir kontrol işlemi başlatılmaz. Sanal işlemci yük altındayken zamanlayıcı süreleri aygıt güncellemelerinin arasında da denetlenir. Etkin kullanımda daha sık uyanmak pil tüketimini artırabilir. Hız kazanımı donanım ve ağ koşullarına bağlıdır.

**Test ayrıntıları** içindeki USB IN paket sınırı, adaptörün fiziksel alım uç noktasındaki azami paket boyutudur. Boş kuyruk süresi, bekleyen alım isteği kalmadığı dönemlerin toplamıdır. TX durum okuma süresi veri aktarımıyla çakışabilir. A-MPDU oranı, geçerli tek hedefli veri çerçeveleri arasındaki toplu gönderim işaretini sayar. Kanal doluluğu yalnızca sürücü geçerli değerler bildirdiğinde gösterilir. Kendi trafiğin de bu orana dahildir. Tek bir sayaçtan parazit veya internet paket kaybı çıkarılamaz.

7.5, ARM64’te sanal işlemcinin bellek erişimlerini hızlandırmayı amaçlar. Android tarafı yoğun veri akışında en fazla sekiz hazır USB yanıtını 16 KiB sınırıyla birlikte gönderir. Seyrek trafikte boş sorguları azaltır. Yeni paket beklemek için aktarımı geciktirmez.

Bilgisayardaki sanal USB testinde iki çekirdek daha hızlıydı. Sanal WPA2 erişim noktasıyla yapılan ayrı bir yerel indirme testinde tek çekirdek daha yüksek ortanca hız verdi. Bu nedenle tek çekirdek varsayılandır. Fiziksel adaptör ve A15 için sonuç değişebilir.

## USB hızını kontrol etme

**Ayarlar → USB performansı → Testi başlat · 6 MB** ile yalnızca USB hattını ölç. Karşılaştırma için önce VPN’i ve diğer aktarımları durdur. Uygulama Cloudflare’dan tek bağlantıyla 2 MB, ardından dört bağlantıyla birer MB indirir. Dosyaları kaydetmez. Her iki hız da bağlantı kurma süresini içerir. Dört bağlantının toplamı indirilen 4 MB’ın ilk isteğin başlangıcından son veri gelene kadar geçen süreye bölünmesiyle hesaplanır. Aktarımlar tam olarak çakışmazsa sonuçta belirtilir.

**İndirme modu** varsayılan olarak Otomatik’tir. 7.3’te paralel indirmeyi kapattıysan Tek bağlantı seçimin korunur. Otomatik mod tek bağlantıyla başlar. Testte iki aktarımın da veri alımı en az 100 ms sürmüşse ve çoklu denemede en az iki akış örtüşmüşse sonuç karşılaştırılır. Dört bağlantının toplam hızı en az %15 daha yüksekse ve veri alımı da yavaşlamadıysa paralel indirmeyi seçer. Hız farkı %15’in altındaysa tek bağlantıyı seçer. Belirsiz sonuç ve iptal, aynı oturumdaki son geçerli seçimi değiştirmez. USB bağlantısı kesilirse ölçüm sıfırlanır. Mod düğmesinden elle Tek bağlantı veya Paralel de seçebilirsin.

**Paralel indirme** yalnızca USB hattını kullanan yeni ve uygun İki Hat indirmelerinde dört bağlantıya kadar kullanır. En az 8 MiB boyut, bilinen uzunluk, güçlü ETag ve bayt aralığı desteği gerekir. Sorgu parametreli adreslerde veya tarayıcı oturumunu kullanan indirmelerde devreye girmez. Ek istekler doğrulanamazsa ilk akıştan devam edilebilir. Bu durumda dosyanın bazı parçaları yeniden indirildiği için veri kullanımı artabilir. Bu seçenek diğer uygulamaların bağlantı sayısını değiştirmez.

**Test ayrıntıları** bölümünde desteklenen adaptör ve sürücü ölçümleri, çekirdek yükleri, USB işlemleri ve ağ sayaçları görünür. Sanal sistemdeki TCP sayaçları klasik ve ARM64 köprülerinde uygulamayla yapılan yerel aktarımı da içerir. Anlık alım ve gönderim hızları Mb/sn cinsindendir. 8 Mb/sn, 1 MB/sn’ye karşılık gelir. 802.11n ibaresi yalnızca örneklenen hızda HT bilgisi gelirse gösterilir. Tekrar ve başarısız gönderim sayıları, alımda düşen paketler, alınan veri ve sanal işlemci kullanımı test öncesi ve sonrası sayaçlardan hesaplanır. USB üzerindeki diğer trafik de bu sayaçlara dahildir. Düşen paket sayısı tek başına internet paket kaybı oranını vermez.

7.4 sürümünde küçük USB gönderimlerinde aynı uç noktaya ait tamamlanmış istekler ile doğrudan bellek tamponları yeniden kullanılır. Sanal işlemcinin adres çeviri önbelleği 256 girdiden 512’ye çıkarıldı. Standart USB ve kablosuz sürücüleri korunur. 7.3 ve 7.4 sürümlerinde hazır USB okuma yanıtları en fazla dörderli aktarılır. Uygulama yeni yanıt gelmesini beklemez. Sanal Ethernet bağlantısında daha büyük paketler kullanılabilir. Bu ayar yalnızca cihaz içindeki özel bağlantıya uygulanır. Fiziksel Wi-Fi ve Android VPN paket boyutları değişmez. İki adaptör aynı frekans bandında bile farklı hızlar verebilir.

**Ayarlar → Gelişmiş ayarlar → İndirme hızlarını ölç** ile bağlı her hat için 2 MB indirilir. Ortalama hız ilk bağlantı süresini içerir. İlk veri süresi ve ilk veri geldikten sonraki yaklaşık aktarım hızı ayrıca gösterilir. Telefon ve USB aynı modeme bağlıysa eşzamanlı ölçümler bant genişliğini paylaşır. Daha iyi karşılaştırma için önce yalnızca telefon Wi-Fi ile ölç, ardından yalnızca USB bağlantısıyla tekrarla. VPN ve diğer aktarımlar kapalı olsun. Karşılaştırmada modem, 2,4 GHz ağı ve konum aynı kalmalı.

**Yerel köprü** telefon ile sanal Linux arasında ölçülür. Gidiş dönüş testinde 16 kez 16 KiB veri gönderilir ve her parçanın geri gelmesi beklenir. Kesintisiz alım testinde 1 MiB veri tek yönde aktarılır. İki test de içeriği doğrular. Bu sonuçlar internet hızı veya üst sınır olarak yorumlanamaz. USB adaptöründen ve modemden geçmezler. Sürücü bildirirse sinyal gücü ve frekans da görünür.

`python3 -B tests/usbbench/run.py --rounds 5 --frames 8192 --limit 3860 --depth 128 --bundle 4` komutu sanal USB girişini, 1536 baytlık blokların içeriğini ve sırasını denetler. 256, 512, 1024, 1024, 512, 256 sırasıyla ikişer başlatma ve her birinde 5 ısınma sonrası turla x86-64 üzerinde 256 ve 512 girdi için sırasıyla 18,11 ve 20,45 MB/sn ortanca değerleri alındı. Bu test fiziksel adaptör, kablosuz sürücü, TLS veya internet kullanmaz.

7.3’teki köprü değişikliği için `python3 -B tests/guest_bridge_test.py` komutu bilgisayarda sanal köprü üzerinden aktarılan veriyi doğrular. `--compare /eski/rvvm --rounds 4` ile iki sürümü dönüşümlü ölçebilirsin. Dört turluk x86-64 testinde 16 KiB bloklarla ısınma sonrası ortanca hız 16,53 MB/sn’den 24,17 MB/sn’ye çıktı. Bu değerler Galaxy A15 veya USB radyosunun hızını göstermez.

## Tüm uygulamalar

Açık VPN varsa durdur. 7.0 ile 9.1 arasındaki sürümlerden biri kuruluysa kaldırmadan 10.0 APK’sını açıp Güncelle’yi seç. Ana ekranda **Tüm uygulamalar** seçeneğini işaretle. Altındaki **Çift hat**, **Telefon** veya **USB** düğmesine dokun. Başlat’a dokun ve ilk kullanımda kapsamı onayla. Çift hatla başlamak için iki Wi-Fi bağlantısı da hazır olmalıdır. Ayrı bağlantılar iki hatta paylaştırılır. Tek bir bağlantının hızı iki hattın toplamı olmayabilir.

Bu mod Android’in geçerli profilde VPN’e verdiği IPv4 TCP ve UDP trafiğini kapsar. Sonradan yüklenen uygulamalar da kapsanır. İki Hat kendi bağlantılarını ayrı yönetir. Sistem istisnaları ve diğer kullanıcı profilleri kapsam dışı kalabilir. Uygulamaları ayrı ayrı seçtiğin liste saklanır. Geri dönmek için VPN’i durdur, işareti kaldırıp Başlat’a dokun. Aşağıdaki uygulama seçimi adımları bireysel mod içindir.

## Güncelleme ve ilk kullanım

1. **Önceki sürümü kaldırmadan** IkiHat-10.apk dosyasını aç ve **Güncelle** seçeneğini kullan. Paket ve imza aynıdır. Tarama, aktarım ve uygulama seçimleri korunur. 10.0 ilk açılışta sistem temasını izler. 6.0 sürümü USB ağlarının parolasını kaydetmediği için ilk bağlantıda yeniden girmen gerekir.
2. **Ana ekran → Telefon Wi-Fi** ile birinci modeme bağlan. USB-N14’ü HP dock’a, dock’u telefona tak. **USB Wi-Fi** satırına dokun. İstenirse Android USB iznini ver. İkinci modemin 2,4 GHz WPA2 Kişisel ağını seç ve parolayı gir. Tekrar kullanmak istersen **Bu ağı hatırla** kutusunu işaretle. **Bağlan** düğmesine dokun.
3. Uygulama yönlendirmek istersen **Uygulamalar** sayfasında seçimlerini gözden geçir ve **Etkinleştir** ile yerel VPN’e izin ver. 6.0’dan kalan kurallar da ilk kez onay ister. Tarayıcı ve dosya aktarımı için VPN şart değildir.
4. Sonraki kullanımda **Ana ekran → Başlat** son kayıtlı USB ağına bağlanır ve önceden onaylanan seçimleri uygular. Sadece telefon Wi-Fi seçili kurallarda USB açılmaz. Kural yoksa Başlat yalnızca USB bağlantısını kurar. **VPN’i durdur** ile USB oturumu açık kalır. USB bağlantısını ayrıca kapatmak için USB Wi-Fi satırından **Bağlantıyı kes** seç. Bu, USB kullanan aktarımları kesebilir.
5. **Dosyalar** bölümünden tarayıcıyı aç, doğrudan bir bağlantıdan indir, dosya yükle veya aktarım geçmişine bak. Tema, hız testi, sürücü bilgileri ve tanı raporu sağ üstteki **Ayarlar** bölümündedir.

## Kayıtlı ağlar ve bağlantı kopmaları

- **Bu ağı hatırla** varsayılan olarak kapalıdır. Açarsan bağlantı kurulup geçerli IP alındıktan sonra ağ adı ve WPA2 erişim anahtarı, Android Keystore ile yönetilen AES-256-GCM anahtarıyla şifrelenir. Ham parola diske yazılmaz. Erişim anahtarı da ağ parolası kadar hassastır. Kayıtlar yalnızca uygulamanın telefondaki yedekleme dışı alanında tutulur. Keystore kullanılamazsa kayıt yapılmaz.
- Birden fazla ağ saklanabilir. Son başarıyla kullanılan kayıt en üsttedir. **USB Wi-Fi → Kayıtlı ağlar** altında bir ağa dokun. Oturum kapalıyken **Bağlan** ve **Parolayı değiştir** seçeneklerini kullanabilirsin. Yeni parola başarılı bağlantıdan sonra kaydedilir. **Unut** ile seçili kaydı silebilirsin. Açık bağlantı sürer, o ağ için adaptör yeniden takıldığında otomatik giriş iptal olur.
- Modem yeniden başlarsa çalışan oturum aynı ağı arar, yeniden IP alır ve eski veri kanallarını kapatır. USB adaptörü çıkarılırsa otomatik yeniden bağlantı için o oturumda ağını kaydetmiş veya kayıtlı bir ağı kullanmış olman gerekir. Adaptör beklenirken Android’in USB izni kaldırılabilir. Bu durumda **İzin ver ve bağlan** düğmesini kullan.
- Yeniden deneme aralıkları 5, 15, 30, ardından en fazla 60 saniyedir. Bu süreler denemeler arasındaki bekleyiştir. Adaptörün ve sanal sistemin açılışı ek zaman alabilir. Yanlış anahtar bildirildiğinde otomatik denemeler durur. İzin istekleri kendi kendine tekrarlanmaz. Kullanıcı durdurursa veya Android uygulama sürecini kapatırsa yeniden **Başlat** gerekir.
- Bağlantının geri gelmesi açık TCP oturumlarının veya yarım dosyaların kesin olarak süreceği anlamına gelmez. Modem internet erişimini kaybederken yerel Wi-Fi açık kalıyorsa bunu **Ayarlar → Gelişmiş ayarlar → İnterneti test et** üzerinden denetleyebilirsin.

### Uygulama başına hat seçimi

1. Telefonu normal Wi-Fi ile birinci modeme bağla. Ana ekrandaki USB Wi-Fi satırından USB-N14’ü ikinci modeme bağla ve IP alınmasını bekle. Yalnız telefon hattını seçeceksen USB gerekmez. Yalnız USB seçersen telefon Wi-Fi bağlantısına gerek yoktur.
2. **Uygulamalar → Uygulama ve hat seç** yolunu izle. Uygulama adını arat, satıra dokun ve kullanacağı hattı seç. Her uygulamayı ayrı ayarlayabilirsin.
3. **Seçili** düğmesi kuralları olan uygulamaları gösterir. **Devam → Etkinleştir** ile Android’in yerel VPN iznini onayla. Arka planda açık kalmış uygulamaları yeniden aç. Başka bir VPN varsa kapanabilir. **Kaydet** düğmesi seçimleri VPN başlatmadan telefonda tutar.
4. İlk denemede çoklu bağlantı açan bir indirme uygulamasını **Çift hat** ile kullan. Ana ekranda yaklaşık toplam VPN indirme hızını görebilirsin. Uygulamalar sayfasındaki iki satır bu oturumda her hattın yaklaşık indirme hızını ve kaç bağlantı üstlendiğini gösterir. Sayılar yüklenen veri miktarını veya hâlâ açık olan bağlantı sayısını göstermez. Sistem DNS bağlantıları sayaca eklenmez. İki Hat’ın kendi dosya aktarım sayacı ayrıdır.
5. **Yönlendirmeyi kapat** veya VPN bildirimindeki **VPN’i kapat** düğmesine dokun. **Uygulama hatlarını düzenle** seçeneğiyle kuralları değiştirmeden önce yönlendirmeyi durdurman istenir. **Sıfırla → Seçimi temizle** kayıtlı kuralları kaldırır. Başlat düğmesi yalnızca daha önce onayladığın kuralları doğrudan açar.

| Seçenek | Ne yapar? |
| --- | --- |
| Android varsayılanı | Uygulamayı İki Hat VPN’inin dışında bırakır. Android başka bir Wi-Fi ağı, Ethernet veya mobil veri kullanabilir. |
| Telefon Wi-Fi | Seçili uygulamanın IPv4 TCP ve UDP bağlantılarını telefonun o sırada bağlı olduğu Wi-Fi ağına sabitler. |
| USB Wi-Fi | Uygulamanın trafiğini USB-N14’ün bağlı olduğu modeme gönderir. |
| Çift hat | Aynı uygulamanın ayrı bağlantılarını iki hat arasında paylaştırır. Daha hızlı hatta genelde daha fazla yeni bağlantı verir. |

Örnek olarak telefonu Turkcell’e ve USB adaptörü Türk Telekom’a bağladıysan tarayıcıya **Telefon Wi-Fi**, bir bulut uygulamasına **USB Wi-Fi**, 1DM’ye **Çift hat** seçebilirsin. Kurallar hat türüne bağlıdır. Telefon başka bir Wi-Fi ağına bağlanırsa yeni ağ kullanılabilir. İki Hat’ın kendi Tarayıcı, İndir ve Yükle özellikleri eskisi gibi bağımsız çalışır. Bunlar VPN listesine eklenemez.

### Hız ve bağlantı davranışı

Güncel ölçüm yoksa başlangıçta telefon için 3 MB/sn, USB için 1,5 MB/sn varsayılır. Çift hat kuralı her yeni bağlantıda hattın tahmini hızını etkin bağlantı sayısının bir fazlasına böler. Tercih ağırlıkları arasındaki oran en fazla 4’e 1 alınır. Son 1,5 saniyede giden trafik görülmeyen veya kapanan bağlantılar yük hesabından çıkar. Hızlı hat boşsa tekil bağlantı orada başlayabilir. Birkaç bağlantı aynı anda açılırsa diğer hat da devreye girebilir. Bu dağıtım, aktarılan bayt miktarını belirlemez. Yeterince trafik varsa iki hattın yakın zamandaki hızına göre ağırlıklar güncellenir. **Ayarlar → Gelişmiş ayarlar → İndirme hızlarını ölç** isteğe bağlıdır. İki ölçüm de başarılı olursa sonuçlar yönlendirmeye uygulanır. Son 15 dakikada aynı hatlar için ölçüm yapılmışsa VPN açılırken bu değerler kullanılır. VPN ve İki Hat aktarımları kapalıyken USB performansı testinden alınan geçerli sonuç da aynı USB oturumunda 15 dakika boyunca VPN’in ilk USB ağırlığını belirleyebilir. Telefon hattının ölçümü korunur. Tek hatta atanmış uygulamanın rotası değişmez. VPN arka planda hız ölçmek için ek dosya indirmez.

Tek bir TCP bağlantısı veya UDP akışı aynı hatta kalır. Bir uygulama tek HTTP/2 veya QUIC bağlantısı kullanıyorsa yalnızca bir modemden trafik geçebilir. Aynı dosyada iki hattı kullanmak için bölümlü indirmeyi destekleyen sunucularda İki Hat’ın **İndir** ekranı da kullanılabilir. Farklı IP adreslerinden gelen bağlantıları kabul etmeyen siteler, oyunlar veya oturum açılan uygulamalar için tek hat seç. Yerel VPN ve USB işleme yükü hızı etkileyebilir.

VPN başlarken seçilen tüm hatlar hazır olmalıdır. VPN açıkken bir hat kesilirse çift hat kuralındaki yeni bağlantılar kalan hat üzerinden açılabilir. Kaybolan hattaki açık bir bağlantı kesilebilir. Tek hatta sabitlenmiş uygulamalar o hattı bekler. USB adaptörünü yeniden bağladıktan sonra gerekirse **USB Wi-Fi** satırından ağa tekrar katıl. Modem yerel ağda görünse bile internet erişimi olmayabilir. Gerekirse **İnterneti test et** seçeneğini kullan.

### Yerel VPN ve gizlilik

Yönlendirme telefonun içinde çalışır. Harici VPN sunucusu, abonelik veya root gerekmez. İnternet trafiği doğal olarak ziyaret ettiğin sunuculara ve DNS çözümleyicilerine ulaşır. VPN ek şifreleme sağlamaz. Uygulamaların kendi HTTPS şifrelemesi geçerlidir. Android VPN’i veya uygulamayı kapatırsa uygulamalar varsayılan ağa dönebilir. Kesintisiz gizlilik veya bağlantı kilidi amacıyla kullanma.

Bireysel modda VPN, başlatıcıda görünen uygulamalar için IPv4 TCP ve UDP destekler. Telefon Wi-Fi için IPv4 DNS gerekir. Android’in ortak DNS hizmetinin istekleri bazen ilgili uygulamayla eşleştirilemez. Bu istekler etkin hatlardan birinin DNS sunucusunu kullanabilir. IPv6, özel DNS ve iş profillerinde sınırlamalar olabilir. Aynı Android kullanıcı kimliğini paylaşan paketler birlikte yönlendirilir. Sistem bir bağlantının sahibini belirleyemezse farklı kuralların olduğu oturumlarda o bağlantı engellenebilir. Böyle bir durumda tek uygulama seçerek dene. UDP bağlantı kimliği sürekli trafikte yaklaşık bir saniyede bir yenilenir.

Kuralların paket adları ve hat seçimleri uygulamanın özel alanında saklanır. Bağlantı tablosu geçicidir. Kullanım özelliği açıkken günlük ve aylık toplamlar paket kimliği ve hat bazında cihazda saklanır. VPN içerikleri diske kaydedilmez. Paket adları, ziyaret edilen adresler ve bağlantı tablosu tanı raporuna eklenmez.

### Tarayıcı ile indirme

1. **Dosyalar → Tarayıcıyı aç** yolunu izle veya **İndir → Tarayıcıdan dosya bul** seçeneğini kullan. Bir HTTPS adresi gir ve **Git** düğmesine dokun. Adres alanındaki aramalar DuckDuckGo’ya gönderilir. Sayfalar Android’in varsayılan bağlantısını kullanır. Mobil veri açıksa sayfalar mobil veriden yüklenebilir.
2. Sitedeki indirme düğmesine dokun. Android System WebView bir dosya bildirdiğinde **İndirme algılandı** penceresi açılır. Sunucuyu, dosya adını ve varsa boyutu kontrol et. Adı düzenleyebilirsin. Uzantı değiştirilemez.
3. **İki hat · Wi-Fi + USB Wi-Fi**, **Yalnız telefon Wi-Fi** veya **Yalnız USB Wi-Fi** seçeneklerinden birini işaretle. Android Ethernet bağlantısı algılarsa Ethernet seçenekleri de görünür. Pasif seçenekler kullanılamaz. Son seçimin sonraki dosyalarda hazırsa işaretli gelir. Yeni bir dosya için her seferinde onay gerekir.
4. **İndir** veya **Sıraya ekle** düğmesine bas. Sunucu ilk denemede doğrulanabilir bölüm indirmeyi desteklemiyorsa seçili kutu, yalnız telefon Wi-Fi hattında yeniden başlamaya izin verir. Kutuyu kapatırsan bu adım atlanır. Aktarım sırasında dosya kimliği, bölüm sınırları veya boyut doğrulanamazsa işlem durur.
5. Sayfada gezinmeye devam edebilirsin. Alttaki hız veya sonuç satırına dokunup **İndir** ekranından ilerlemeyi, her hattın indirdiği miktarı ve sırayı kontrol et. Dosya **İndirilenler → İki Hat** klasörüne kaydedilir.

İndirme penceresi çıkmazsa doğrudan bir dosya bağlantısına uzun bas. Adresin kendisi bir dosyaysa **••• → Açık adresi indir** seçeneğini de kullanabilirsin. **Son indirmeyi tekrar seç** en son algılanan adresi yeniden önerir. İndirme başlatmak için otomatik bir komut vermez. Bir hat sonradan bağlandıysa seçimi tekrar aç.

Bu özellik, uygulama içi tarayıcının bildirdiği ve yeniden HTTPS GET isteğiyle indirilebilen dosyalar içindir. Chrome ve diğer uygulamalardaki indirmeleri dinlemez. Bazı giriş sayfaları, POST ile üretilen dosyalar, tek kullanımlık veya IP’ye bağlı bağlantılar, blob adresleri, video akışları ve DRM korumalı içerikler bu yolla alınamaz. Resim gibi tarayıcıda açılan içeriklerde otomatik pencere çıkmayabilir. Sunucu HTML giriş sayfası döndürürse aktarım durur.

### Tarayıcı gizliliği

Tarayıcı isteğe bağlı açılır ve Android System WebView kullanır. WebView’in güncel olması gerekir. Site JavaScript ve yerel depolama kullanabilir. Üçüncü taraf çerezleri, yerel dosya erişimi, konum ve güvensiz karışık içerik kapalıdır. WebView normal oturum verilerini cihazda tutabilir. **Tarayıcı → ••• → Tarayıcı verilerini temizle** açık sayfayı kapatır, son indirme bağlantısını, çerezleri, site depolamasını ve önbelleği temizler. Oturum gerektiren aktarımlar etkilenebilir. Kayıtlı dosyalar korunur.

**Bu site için tarayıcı oturumumu kullan** kutusu yalnızca açık sayfa ile dosyanın HTTPS sunucusu ve portu aynı olduğunda görünür. Başlangıçta kapalıdır. Açarsan indirme sırasında o adrese uygun güncel çerezler, tarayıcı kimliği ve sitenin kök adresi kullanılabilir. Başka bir sunucu veya porta yönlendirmede bu bilgiler eklenmez. İndirme seçicisi ve kuyruk bağlantıları yalnızca bellekte tutar. Paylaşılan veya kopyalanan imzalı adresler erişim yetkisi içerebilir. Güvenmediğin dosyaları açma.

### Dosya aktarımı

- İndir ekranındaki Duraklat ve Devam et aynı oturum içinde çalışır. Uzun bir duraklamada sunucu bağlantıyı kapatabilir. Tek hat indirmesinde kısmi veriyi tamamlamak için boyut, güçlü ETag ve aralık yanıtı doğrulanır. Önbellekte doğrulanabilir bir kayıt kaldıysa aynı adresi yeniden girerek devam edebilirsin.
- İki hatlı indirmede hızlı hat daha fazla parça alır. Bir hat art arda bağlantı hatası verirse aynı parçanın kalanı diğer hattan istenir. Sunucu dosya kimliğini doğrulamazsa işlem durur. Tek hat seçildiğinde başka hatta geçilmez. Yüklemeler yinelenmez.
- Aktarım ekranı ve Android bildirimi İki Hat dosya aktarımının yaklaşık hızını gösterir. VPN trafiği ve diğer uygulamalar bu sayaca dahil değildir. Bildirim için Android izni gerekir.
- Ayarlar içindeki tema düğmesi temayı değiştirir. Seçim kaydedilir.

## USB adaptörü için ayrıntılı kurulum

1. Telefonun Wi-Fi ayarlarından Turkcell ağına bağlan. Uygulama Android’in varsayılan ağını değiştirmez. İlk denemede dock’un Ethernet girişini boş bırak.
2. USB-N14 adaptörünü HP dock’a tak. Dock’u telefona bağla. Adaptör tekrar tekrar kopuyorsa ve dock destekliyorsa dock’a güç ver.
3. **USB Wi-Fi → İzin ver ve ağları tara** seç. USB iznini yalnızca beklenen adaptöre ver. Kayıtlı ağ yoksa izinli adaptör bu ekran açıldığında otomatik taranır. Bunun için otomatik tarama kutusu işaretli ve giriş alanları boş olmalı. İlk başlatmada sanal sistemin yüklenmesini bekle.
4. **Tüm ağları göster** ile listeden Türk Telekom modeminin 2,4 GHz ağını seç. Liste sinyal gücü, frekans ve güvenlik bilgisini gösterir. Görünmeyen bir ağı elle girebilirsin. Seçim süresi 5 dakikadır. WPA2 Kişisel AES parolasını yalnızca uygulamaya gir. Büyük ve küçük harfler ile boşluklar önemlidir. SSID 1–32 bayt, parola 8–63 bayt olmalıdır. Yalnız WPA3, kurumsal ağ, giriş sayfası ve IPv6 ile sınırlı ağlar desteklenmez.
5. **Bağlan** seç. Başlangıç birkaç dakika sürebilir. Bildirim izni verirsen devam eden işi bildirimden durdurabilirsin. **Bağlı** ifadesi yalnızca yerel bağlantıyı gösterir.
6. **Ayarlar → Gelişmiş ayarlar → İnterneti test et** seç. Her iki hat için ayrı ayrı **İnternet var** görmelisin. Test Google bağlantı denetimi sunucusuna gider. **İndirme hızlarını ölç** bağlı her hattan Cloudflare’dan 2 MB indirir. **Yükleme hızlarını ölç** seçilirse her hattan aynı hizmete 1 MB sıfır verisi yollanır. Telefonundaki dosyalar teste dahil edilmez. Bu ölçüm anlıktır ve bağlantı kurma süresini içerir.
7. **Dosyalar → Bağlantıdan indir ve sırayı gör** ekranında doğrudan HTTPS dosya bağlantısını yapıştır. Alternatif olarak tarayıcıda dosya bağlantısını İki Hat ile paylaş ve uygulamada indirmeyi başlat. Başka bir uygulamadaki indirme otomatik olarak aktarılmaz.
8. Bittiğinde ana ekrandaki USB Wi-Fi satırından oturumu kapat. Sanal sistem 256 MiB konuk belleği ve ek işlem gücü kullanır. Uzun süre açık kalması pil tüketimini ve ısınmayı artırabilir.

## Hat seçimi

- **Yalnız USB Wi-Fi** indirmeyi USB-N14’e yönlendirir. VPN listesine eklenmeyen uygulamalar Android’in varsayılan hattını kullanmaya devam eder.
- **Wi-Fi + USB Wi-Fi** iki farklı bağlantı ile aynı dosyanın ayrı bölümlerini çeker. Sunucunun HTTP 206, doğru Content-Range ve sabit güçlü ETag sağlaması gerekir. Sunucu tek IP gerektiriyorsa veya bölümler değişirse işlem durur. Böyle dosyalarda tek hat seç. Hızlar her durumda toplanmaz.
- **Wi-Fi + Ethernet** Android’in dock üzerinden ayrı Ethernet ağı sunması halinde kullanılabilir. Bu seçenek için modemin LAN portu dock’a kabloyla bağlı olmalıdır. Dock’un RTL8153 çipinin USB cihazı olarak görünmesi tek başına yeterli değildir.
- **Varsayılan dışındaki hat** bağlı bir USB-N14 oturumuna öncelik verir. Yoksa Wi-Fi ve Ethernet arasından Android’in varsayılanı olmayanı seçer.

İki Hat dosya aktarımı USB üzerinden HTTPS 443 kullanır. Telefonun Wi-Fi ayarlarına ikinci bir ağ eklenmez. İsteğe bağlı yerel VPN ayrıca başlatılabilir. Bir VPN kullanıyorsan USB üzerinden yapılan indirme telefonun VPN tünelinden geçmez. İndirilenler, İki Hat alt klasörüne yazılır. Geçici dosya ve son kopya için yaklaşık iki dosyalık alan ayır. Kayıt sonunda gösterilen SHA-256 değerini dosya sahibinin verdiği özetle karşılaştırabilirsin. Sunucu doğrulaması yapılmadan hesap isteyen veya imzalı geçici bağlantılar çalışmayabilir.

## Yükleme ve indirmeyi ayırma

Türk Telekom modemi USB-N14’e bağlıyken **İndir → Yalnız USB Wi-Fi** ve **Yükle → Telefon Wi-Fi** seçersen indirmeyi Türk Telekom, yüklemeyi Turkcell üstlenir. İki seçimi tersine de çevirebilirsin. Ayarlar birbirinden bağımsız kaydedilir. Bir indirme ve bir gönderim aynı anda çalışabilir. Tek dosyanın yüklenmesi için bir hat seçilir.

1. **Yükle → Telefondan dosya seç** ile göndermek istediğin yerel dosyayı belirle. Bulut dosya sağlayıcıları önce kendi varsayılan ağlarından dosya alabilir.
2. Sunucunun verdiği doğrudan HTTPS yükleme adresini yapıştır. Bir bulut hizmetinin normal web sayfası bu amaçla kullanılamaz. Hedef olarak yalnızca dosyayı paylaşmak istediğin güvenilir sunucuyu kullan.
3. Hattı seç. Sunucunun istediği yönteme göre **PUT** (örneğin imzalı bir yükleme adresi) veya **POST** (multipart/form-data, alan adı file) seç.
4. **Gönderimi gözden geçir** ile dosyayı, hedef sunucuyu, yöntemi ve hattı kontrol et. **Gönder** ile başlat. PUT aynı hedefteki içeriğin üzerine yazabilir. Otomatik yönlendirme ve yükleme tekrarı yapılmaz. Kesilirse sunucuya ulaşan miktarı kontrol et.

### Kuyruk ve geçmiş

İndirme sürerken ikinci bir HTTPS adresi girip **Sıraya ekle** seç. Her dosya için ayrı hat belirleyebilirsin. En fazla 10 dosya bekler. Birinin sırası geldiğinde seçtiğin bağlantı türü yoksa işlem atlanır. Diğer dosyalar sırayla devam eder. Hat seçimi Wi-Fi adı yerine bağlantı türüne göre yapılır. Örneğin telefon farklı bir modeme geçtiyse yeni indirme yeni modemi kullanabilir.

İptal düğmesi etkin dosyayı durdurur. Bekleyenleri ayrıca kaldırabilirsin. Tümünü durdurmak için bildirimdeki düğmeyi kullan. Son 10 işlemin özeti bu cihazda kalır. Dosyalar → Aktarım geçmişi bölümünde silebilirsin. Uygulama işlemi sonlandırılırsa kuyruk ve yarım aktarımlar otomatik devam etmez. Geçmiş, dosya adlarını ve adresleri içermez.

## Sorun giderme ve gizlilik

**Ayarlar → Gelişmiş ayarlar → Cihaz ve sürücüler** USB listesini, aygıt kimliklerini, bilinen modellerin gerektirdiği sürücüleri, izin ve kanal durumunu gösterir. Doğrulama ARM64 çalıştırıcısını denetler ve üç bileşenin SHA-256 özetini imzalı APK’daki listeyle karşılaştırır. Bir paketin sağlam olması donanım uyumluluğunu kanıtlamaz. Çalışan rt2800usb sürücüsünün wlan0 arayüzü oluşturması ayrıca denetlenir. Bilinmeyen adaptörlere otomatik sürücü indirilmez.

**Bağlı Wi-Fi adını göster** isteğe bağlıdır. Android, dahili Wi-Fi adını okumak için hassas konum izni ve açık konum hizmeti isteyebilir. Uygulama GPS konumu istemez, ağ listesi telefonda kalır. USB adaptörünü kullanmak için telefonun Wi-Fi adını gösterme izni gerekmez. İzinleri sistem ayarlarından değiştirebilirsin.

**Takılı** yalnızca USB aygıtının göründüğünü belirtir. Çip kontrolünde hata varsa USB-N14’ü ayrı tutup yeniden tak ve USB erişim iznini kontrol et. Kullanımda olan sürücü zorla ayrılmaz. Başlatma sırasında Android uygulama sürecini kısıtlayabilir. Başarısız olursa **Ayarlar → Gelişmiş ayarlar → Tanı raporunu kopyala** ile raporu incele. Raporda ağ adı, parola ve indirme adresi yer almaz. Paylaşmadan önce içeriği kontrol et. Şifreni göndermene gerek yok.

Uygulama SSID ile paroladan WPA2 anahtarı türetir. Anahtar geçici olarak yerel Linux konuğunun RAM’inde kullanılır. Şifreli ağ kaydı yalnızca kullanıcı seçerse oluşturulur. Bağlantı komutuyla Linux sürücüsü adaptörün çalışma belleğine rt2870.bin yükleyebilir. EEPROM yazma istekleri USB köprüsünde engellenir. USB köprüsü yalnızca telefonun geri döngü adresinde oturum anahtarıyla çalışır. Bağlantı testi ve hız ölçümü isteğe bağlıdır. Telemetri hizmeti yoktur.

## Derleme

Kaynak arşivine imzalama anahtarı dahil edilmemiştir. Yeniden derleme için ayrı bir anahtar oluştur. Araçlar Linux, JDK 17, Android API 35 android.jar, Android Build Tools 35, NDK r27c, Python 3, Go 1.24.6, GNU make, kmod, OpenSSL ve zip. Proje kökünden çalıştır. Aşağıdaki /tmp yolları bu derleme için boş olmalıdır.

1. vm/kernel/README.md dosyasındaki adımlarla /tmp/guestkernel/Image ve /tmp/guestkernel/root hazırla. Kaynak referansları için vm/kernel ve vm/rt9 dizinlerine bak.
2. vm/rvvm/BUILD-TR.md içindeki yönergelerle /tmp/vm/rvvm, /tmp/vm/libguest.so ve /tmp/vm/fw.bin üret.
3. `vm/rt9/README.md` ile iki modülü `/tmp/rt9/out` altında derle. `vm/guest/README.md` ile /tmp/linkagent üret. Başlangıç arşivi komutu `IH_RT9=/tmp/rt9/out sh vm/guest/build.sh /tmp/guestfs /tmp/guestkernel/root /tmp/linkagent` olmalıdır. Standart modüller de arşivde kalır.
4. `vm/uml9/README.md` adımlarını izle. Üretim derlemesi için yeni bir çalışma dizini kullan. `UML` değişkeni libuml.so ve libstub.so dosyalarının bulunduğu dizindir. Varsayılanı /tmp/uml9 olarak belirlenmiştir. Betik özgün kaynakları indirip doğrular. Test radyolarının olduğu derlemeyi APK’ya koyma.
5. `sh vm/armguest/build.sh /tmp/armfs9` ve `sh vm/launcher9/build.sh /tmp/launch9/liblaunch.so` komutlarını çalıştır. Yerel köprünün sınamaları için `python3 vm/launcher9/test.py` betiğine bak. Başlatıcı için NDK r27c gerekir.
6. vm/phone/README.md adımlarıyla vm/phone/build.sh çalıştır ve /tmp/vm/libphone.so üret. Bu bileşen telefon Wi-Fi ağı için gereklidir.
7. ANDROID_JAR, BUILD_TOOLS, KEYSTORE ve PASS ortam değişkenlerini ayarla. İlk ikisi android.jar dosyası ve build-tools dizinidir. Diğer ikisi yerel imza deposu ve parolasıdır. bash build.sh çalıştır. Sonuç üst klasörde IkiHat-10.apk olarak oluşur. src, res ve AndroidManifest.xml uygulamaya aittir. tests içindeki Android taklit sınıfları APK’ya girmez.

## Doğrulama

10.0 için proje kökünde aşağıdaki testleri çalıştırabilirsin. Sanal Wi-Fi testleri için aşağıda belirtilen test paketleri gerekir.

```sh
sh vm/rt9/test.sh
python3 -B tests/guest_rx_test.py
python3 -B tests/guest_rx_test.py --aggregate
sh tests/guest_wire_test.sh --vsock --aggregate
sh tests/vsock/stream.sh
sh tests/vsock/ring.sh
sh tests/guest_wire_test.sh --vsock
TEST_VSOCK=1 python3 -B tests/guest_wifi_test.py --java
python3 -B tests/guest_reconnect_test.py --vsock
python3 -B tests/guest_reconnect_test.py --fallback
python3 -B tests/guest_vpn_test.py --vsock --rounds 16
python3 -B tests/guest_transport_test.py --mode both --boots 2 --trials 4
python3 -B tests/usbbench/run.py --frames 8192 --rounds 4 --limit 3860 --bundle 4 --vsock
```

Sanal USB ölçümünü klasik yolla tekrarlamak için son komuttaki `--vsock` seçeneğini kaldır. Hız ölçümleri fiziksel USB adaptörünün radyo davranışını veya telefonun işlemci ve pil sınırlarını göstermez.

- `sh tests/usbwire/run.sh` ile geciken bir TX durum okuması sırasında toplu USB alım ve gönderimlerinin sürdüğünü, diğer kontrol isteklerinin sırasını, hataları ve kapanışı sına. Test fiziksel USB aygıtı gerektirmez.
- `TEST_80211N=1 TEST_SINGLE_HT=0 python3 -B tests/guest_wifi_test.py --java` komutunu önce olduğu gibi, ardından `TEST_SINGLE_HT=1` ile çalıştır. Sanal erişim noktası WPA2 ve WMM açıkken bildirilen 802.11n hız maskesini kontrol eder. HTTPS üzerinden indirilen dosya bayt düzeyinde doğrulanır.
- `python3 -B tests/timer/timer_test.py /tmp/vm/rvvm /tmp/vm/fw.bin /tmp/guestkernel/Image /tmp/guestfs/root.gz` komutu aynı sanal makinede önce eski zamanlamayı, sonra güncel ayarı çalıştırır. CLANG değişkenini RISC-V ve LLD destekli clang yoluna ayarla. Bu deney bekleme gecikmesini ölçer.

- tests/vault/WifiVaultTest.java dosyasındaki altı test şifreli kayıt, güncelleme, silme ve hata davranışını sınar. Android 15 ve 17 benzetiminde geçici bir test anahtarı kullanılır. Gerçek cihazın Keystore davranışı ayrıca doğrulanmalıdır.
- tests/retry/run.sh ile USB çıkarma ve takma, sistem izinleri, geri çekilen istekler, kayıt hataları, yanlış parola ve bekleme aralıkları Android 17 benzetiminde sınanır. Testte yerel bir Python süreci konuk ağ bağlantısını taklit eder. tests/vpnstats/run.sh ile VPN sayaçları ve oturum geçişleri denetlenir. Her iki koşucu için ANDROID_JAR, ROBO_DIR ve JAVA21 ayarla. Robolectric 4.18.1 bağımlılık düzeni koşucuların başında açıklanır.
- python3 tests/guest_reconnect_test.py ile sanal erişim noktası kapatılıp açılır. Eski kanalın kapanışı, yeni DHCP yanıtı, VPN DNS trafiği ve yanlış parola bildirimi kontrol edilir.

- sh tests/router/run.sh uygulama kuralları, hat dağılımı, bağlantı kesilmesi, UDP sahipliği, hatalı paketler ve bellek sınırlarını sınar.
- sh tests/pipe/run.sh iki yerel kanalda eşzamanlı 8192 istek ve yanıtı, dolu kuyrukları ve kapanışı sınar.
- vm/phone altındaki Go ve JNI testleri telefon kanalını yerel sunucularla sınar. Gerçek Android ağ bağlama çağrısı bu testlerde taklit edilir.
- python3 tests/guest_vpn_test.py --rounds 32 tek sanal kablosuz ağ oturumunda 32 kez VPN açıp kapatarak 128 TCP ve 256 UDP aktarımını kontrol eder.
- tests/ui/PickerTest.java, Android 15 ve 17 benzetimlerinde 92 örnek uygulama ile seçme, arama ve kayıtlı kuralların düzenlenmesini denetler. tests/ui/SmokeTest.java ayrıca çevrimdışı kaydı, aynı kullanıcı kimliğine ait çakışan kuralları, onayı ve VPN hizmetinin iptalini sınar.

- sh tests/web/run.sh tarayıcı dosya adı kurallarını, oturum bilgilerinin kapsamını, yönlendirmeleri, tek ve çift hatla indirme davranışını ve sunucu bölüm indirmeyi desteklemediğinde tek hatta geçişi yerel olarak sınar.
- tests/TransferTest.java, Transfer.java ile JDK 17 üzerinde çalışır. Tek hat, paralel aralıklar, değişen dosya kimliği, eksik veri, yeniden deneme, HTTPS, paralel USB indirme ve iptal için 39 test içerir.
- sh tests/usbspeed/run.sh tek ve dört bağlantı ölçümlerini, örtüşmeyi, kesintiyi ve hatalı yanıtları yerel olarak sınar.
- sh tests/usbwire/burst.sh art arda tamamlanan USB yanıtlarının sırasını, boş okumaları ve eşzamanlı iptali sınar.
- sh tests/upload/run.sh, PUT ve POST için 13 yerel test çalıştırır. tests/link/run.sh yerel TLS sunucusuna dört farklı biçimde 192013 baytlık örnek veri gönderir ve içeriği doğrular.
- vm/guest/linkagent_test.go, Go bağlantı programının SSID ve güvenlik ayrıştırma testlerini içerir. Testi çalıştırmak için vm/guest/linkagent_test.go dosyasını vm/ dizinine kopyalayıp orada go test linkagent.go vpn.go linkagent_test.go çalıştır.
- sh tests/usbwire/run.sh ve sh tests/link/run.sh Android USB arayüzünün taklitleriyle yerel protokolü ve TLS sertifika denetimini sınar.
- bash tests/guest_wire_test.sh gerçek konuk çekirdeğinin taklit RT5372 yanıtlarıyla wlan0 oluşturduğunu sınar.
- python3 tests/guest_wifi_test.py --java, USB katmanı yerine iki sanal radyo kullanır. Önce ağ listesini kontrol eder, ardından WPA2, DHCP, DNS ve TLS üzerinden Java indirme koduna rastgele 262144 bayt gönderilir. Sunucu ve istemci dosyaları birebir karşılaştırılır.
- tests/ui/SmokeTest.java, Robolectric 4.18.1 ve JUnit 4 ile Android 17 ve sdk=35 seçilerek Android 15 arayüzlerinde denendi. Üç ana sekme, kayıtlı ağ penceresi, tarayıcıda indirme onayı, dosya adını düzenleme, tek ve çift hatla sıraya ekleme, liste seçimi, kuyruk kapasitesi, bağlantı olmayan durumlar, taklit adaptörün eklenip çıkarılması ve tanı raporunda parola bulunmaması sınandı. Ayrıca geçici bir indirme ile MediaStore kaydı, dosya içeriği ve SHA-256 özeti karşılaştırıldı. Android 17 benzetiminde Robolectric dosya erişimi için Java 21 koşucusuna --add-opens=java.base/java.io=ALL-UNNAMED parametresi verildi.

- python3 tests/guest_wifi_test.py sanal ağdaki DNS sunucusuna TCP ve UDP paketleri göndererek VPN aktarımını sınar. Android VPN onay penceresi ve gerçek uygulama trafiği bu teste dahil değildir.

Bunlar ayrı benzetim testleridir. Arayüz testi WebView indirme bildirimini taklit eder. Gerçek bir sitede WebView ile uçtan uca indirme sınanmadı. Android üzerinde fiziksel USB aktarımı, dahili Wi-Fi ile eşzamanlı gerçek trafik, gerçek kullanım hızı ve pil tüketimi henüz ölçülmedi.

## Lisanslar

Lisanslar uygulama içindeki Ayarlar sayfasında ve licenses klasöründe bulunur. Değiştirilmiş RVVM kaynakları vm/rvvm altında, OpenSBI kaynak paketi alt dizininde, konuk Linux kullanıcı alanının lisansları ve ilgili kaynak arşivleri vm/guest altında yer alır. Ralink firmware dosyası özgün ikili biçimiyle dağıtılır ve LICENCE.ralink-firmware.txt koşullarına tabidir. Debian Linux 6.12.117-1 kaynak bilgileri vm/kernel ve vm/rt9 altındadır.
