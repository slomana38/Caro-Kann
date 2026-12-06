# Caro-Kann

Caro-Kann, Rust projeleri ve harici araçlarla çalışmak için IntelliJ tabanlı bir Windows x64 geliştirme ortamıdır. İlk derlemede IntelliJ Platform, JetBrains Runtime ve Kotlin derleyici dosyaları indirilir; indirmeler ve derleme ara dosyaları `.build/` içinde tutulur. Taşınabilir uygulamayı başlatmak için indirme gerekmez.

## Gereksinimler

- Windows x64
- Python 3.12 veya üzeri (`tarfile` veri çıkarma filtresi için)
- Paketleme için Windows .NET Framework 4.x derleyicisi (`csc.exe`)
- İlk derlemede gerekli arşivleri indirmek için internet bağlantısı

Platform derlemesi `262.8665.337` sürümüne sabitlenmiştir; dağıtım JetBrains Runtime'ı da içerir.

## Derleme

PowerShell'i proje klasöründe açın:

```powershell
python build.py
```

Bu komut uygulamayı oluşturur ve `dist/Caro-Kann-0.1.0-windows-x64.zip` paketini yazar. Paketlemeden yalnızca açılmış uygulamayı oluşturmak için:

```powershell
python build.py --app-only
```

Uygulama `.build/Caro-Kann/Caro-Kann.exe` yolunda bulunur. Araç adaptörü testlerini derleyip çalıştırmak için:

```powershell
python build.py --test
```

## Workspace ve araçlar

Karşılama ekranından **Open Folder** ile mevcut klasörü açın veya **New Workspace** ile yeni bir klasör oluşturun. Rust workspace kökünde `Cargo.toml` varsa Caro-Kann ilk açılışta **Cargo Check**, **Cargo Run** ve **Cargo Test** çalıştırma yapılandırmalarını ekler. Cargo komutu PATH üzerinde bulunmalıdır; varsayılan çalıştırılabilir dosya `cargo.exe`'dir. Bir alt klasörden çalıştırılsa da en yakın üst `Cargo.toml` kök olarak kullanılır.

**External Tool** yapılandırmasıyla başka bir derleyici veya proje aracı çalıştırılabilir. Çalıştırma yapılandırmalarında araç, çalıştırılabilir dosya, çalışma klasörü ve ek argümanlar ayarlanır; göreli klasör yolları workspace köküne göredir.

Harici aracın **Zet diagnostics v1** çıktısı için stdout'ta satır başına bir JSON nesnesi kullanın. Tanınan kayıt biçimi:

```json
{"version":1,"type":"diagnostic","file":"src/main.zet","line":3,"column":5,"severity":"error","message":"Örnek ileti"}
```

`version` değeri `1`, `type` değeri `diagnostic` olmalı; `message` metin olmalıdır. `file`, `line`, `column` ve `severity` isteğe bağlıdır. Satır ve sütun pozitif tam sayı olarak verilir; konumlar workspace köküne göre çözülür. Desteklenmeyen veya bozuk JSON satırları araç çıktısı olarak gösterilir. Bu adaptör genel amaçlıdır: Zet derleyicisi ve dilbilgisi henüz bu projede tanımlı değildir.
