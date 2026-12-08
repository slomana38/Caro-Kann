# Caro-Kann

Caro-Kann, Rust projeleri ve harici araçlarla çalışmak için IntelliJ tabanlı bir Windows x64 geliştirme ortamıdır. İlk derlemede IntelliJ Platform, JetBrains Runtime, Kotlin derleyici dosyaları ve sabitlenmiş Inno Setup derleyicisi indirilir; indirmeler ve derleme ara dosyaları `.build/` içinde tutulur. Taşınabilir uygulamayı başlatmak veya kurulum EXE'sini hedef bilgisayarda çalıştırmak için indirme gerekmez.

## Gereksinimler

- Windows x64
- Python 3.12 veya üzeri (`tarfile` veri çıkarma filtresi için)
- Paketleme için Windows .NET Framework 4.x derleyicisi (`csc.exe`)
- İlk derlemede platform, derleyici ve paketleme araçlarını indirmek için internet bağlantısı

Platform derlemesi `262.8665.337` sürümüne sabitlenmiştir; dağıtım JetBrains Runtime'ı da içerir.

## Derleme

PowerShell'i proje klasöründe açın:

```powershell
python build.py
```

Bu komut uygulamayı oluşturup kurulum ve taşınabilir dağıtımı paketler:

- `dist/Caro-Kann-0.1.1-setup-windows-x64.exe` — çevrimdışı kurulum programı
- `dist/Caro-Kann-0.1.1-windows-x64.zip` — taşınabilir uygulama
- `dist/SHA256SUMS.txt` — dağıtım dosyalarının SHA-256 özetleri

Yalnızca kurulum EXE'sini paketlemek için:

```powershell
python build.py --setup-only
```

Paketlemeden yalnızca açılmış uygulamayı oluşturmak için:

```powershell
python build.py --app-only
```

Uygulama `.build/Caro-Kann/Caro-Kann.exe` yolunda bulunur. Araç adaptörü testlerini derleyip çalıştırmak için:

```powershell
python build.py --test
```

## Kurulum ve kaldırma

Kurulum EXE'si Windows x64'e çevrimdışı kurulabilir ve kullanıcı hesabına yüklenir. Windows 10 x64 veya üzeri gerekir; EXE şu anda kod imzası olmadan dağıtılır. Varsayılan konum `%LOCALAPPDATA%\Programs\Caro-Kann`'dır. Başlat menüsü kısayolu oluşturulur; masaüstü kısayolu isteğe bağlıdır. Uygulama Windows **Installed Apps** üzerinden kaldırılabilir. Kaldırma, çalışma alanlarını ve kullanıcı ayarlarını silmez.

### Çevrimiçi bootstrap sihirbazı

En son kararlı GitHub sürümünün çevrimdışı kurulum programını indiren bootstrap EXE'sini oluşturmak için:

```powershell
python build.py --bootstrap-only
```

Yerel çıktı sabit olarak `dist/Caro-Kann-Setup.exe` adını alır. Sihirbaz, özel `slomana38/Caro-Kann` deposundaki en son kararlı release'i kullanır; varsayılan dil İngilizcedir ve Türkçe seçilebilir. Depo özel olduğu için `Contents: Read-only` yetkili fine-grained GitHub personal access token gerekir. Token'ı maskeli alana yazın veya `CARO_KANN_GITHUB_TOKEN` ortam değişkenini kullanın.

`v0.1.1`, ilk GitHub Release olacaktır. Her release'te tag ile sürümü eşleştirin: örneğin `v0.1.1` için `Caro-Kann-0.1.1-setup-windows-x64.exe` çevrimdışı kurulum dosyasını, `Caro-Kann-0.1.1-windows-x64.zip` taşınabilir paketi ve `SHA256SUMS.txt` özet dosyasını yükleyin. Setup EXE'si için GitHub release asset'inin SHA-256 digest değeri de bulunmalıdır; bootstrap sürüme uygun setup dosyasını ve digest'i doğrular.

## Workspace ve araçlar

Karşılama ekranından **Open Folder** ile mevcut klasörü açın veya **New Workspace** ile yeni bir klasör oluşturun. Rust workspace kökünde `Cargo.toml` varsa Caro-Kann ilk açılışta **Cargo Check**, **Cargo Run** ve **Cargo Test** çalıştırma yapılandırmalarını ekler. Cargo komutu PATH üzerinde bulunmalıdır; varsayılan çalıştırılabilir dosya `cargo.exe`'dir. Bir alt klasörden çalıştırılsa da en yakın üst `Cargo.toml` kök olarak kullanılır.

**Open Folder** ve **New Workspace** klasör seçicileri varsayılan olarak `user.home/Caro-KannProjects` klasörünü önerir. IDE'de özel bir başlangıç klasörü varsa bu ayar korunur.

Mevcut projeye klasör eklemek için **File > Workspace Folders…** yolunu açın. İletişim kutusundaki **Folder path** alanına yolu yazın veya **Browse…** ile klasörü seçin, ardından **Attach Folder**'a basın. Bağlı klasörü listeden seçip **Detach** ile veya Project ağacında sağ tıklayıp **Detach Folder from Workspace** ile ayırabilirsiniz. IDE'nin **File > Open** akışı ayarlarınıza göre **Attach**, **This Window** ya da **New Window** seçeneklerini sunar. Yerel IDE menüsündeki **Mark Directory As** komutuyla klasörleri source, test source veya excluded olarak işaretleyin. Cargo projesi olarak eklenen kök için Cargo çalıştırma yapılandırmaları otomatik oluşturulur; klasörü ayırmak diskteki dosyaları silmez, yalnızca workspace bağlantısını ve o köke ait otomatik Cargo yapılandırmalarını kaldırır.

**External Tool** yapılandırmasıyla başka bir derleyici veya proje aracı çalıştırılabilir. Çalıştırma yapılandırmalarında araç, çalıştırılabilir dosya, çalışma klasörü ve ek argümanlar ayarlanır; göreli klasör yolları workspace köküne göredir.

Harici aracın **Zet diagnostics v1** çıktısı için stdout'ta satır başına bir JSON nesnesi kullanın. Tanınan kayıt biçimi:

```json
{"version":1,"type":"diagnostic","file":"src/main.zet","line":3,"column":5,"severity":"error","message":"Örnek ileti"}
```

`version` değeri `1`, `type` değeri `diagnostic` olmalı; `message` metin olmalıdır. `file`, `line`, `column` ve `severity` isteğe bağlıdır. Satır ve sütun pozitif tam sayı olarak verilir; konumlar workspace köküne göre çözülür. Desteklenmeyen veya bozuk JSON satırları araç çıktısı olarak gösterilir. Bu adaptör genel amaçlıdır: Zet derleyicisi ve dilbilgisi henüz bu projede tanımlı değildir.
