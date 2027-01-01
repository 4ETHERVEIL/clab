# Colab Pribadi

Aplikasi Android (Kotlin + Jetpack Compose) berbahasa Indonesia untuk terhubung langsung ke **Google Colab** milik Anda melalui **Colab API resmi** (`colaboratory.googleapis.com`, v1beta) dan runtime proxy Jupyter. Anda login dengan akun Google sendiri memakai OAuth 2.0 + PKCE (AppAuth), membuat/memilih runtime, menulis dan menjalankan kode Python, melihat output teks dan grafik, menjelajahi berkas `/content`, serta menjalankan **Job 24/7 best-effort** dengan auto-resume dan checkpoint.

> Aplikasi ini tidak resmi dan tidak berafiliasi dengan Google. Gunakan sesuai [Google Colab Terms of Service](https://colab.research.google.com/terms/). Colab API masih berstatus beta (v1beta); detail API dapat berubah.

---

## Daftar isi

1. [Fitur](#fitur)
2. [Batasan penting](#batasan-penting)
3. [Kebutuhan](#kebutuhan)
4. [Persiapan Google Cloud (wajib)](#persiapan-google-cloud-wajib)
5. [Konfigurasi proyek](#konfigurasi-proyek)
6. [Build dan menjalankan](#build-dan-menjalankan)
7. [Cara memakai aplikasi](#cara-memakai-aplikasi)
8. [Mode Job 24/7 best-effort](#mode-job-247-best-effort)
9. [Pemecahan masalah](#pemecahan-masalah)
10. [Struktur proyek](#struktur-proyek)
11. [Privasi dan keamanan](#privasi-dan-keamanan)

---

## Fitur

- **Login Google (OAuth 2.0 + PKCE, AppAuth)** dengan scope `https://www.googleapis.com/auth/colaboratory`, `openid`, dan `email`. Access token di-refresh otomatis; refresh token disimpan hanya di penyimpanan privat aplikasi.
- **Tab Runtime**: membaca tier langganan Colab (Free / Pro / Pro+), daftar spesifikasi runtime yang eligible (CPU / GPU / TPU, standard / high-RAM), membuat runtime, memilih & menghubungkan runtime, serta menghapus runtime.
- **Tab Kode**:
  - Editor Python dengan contoh siap pakai (grafik matplotlib dan job 24/7).
  - Eksekusi interaktif dengan streaming output real-time (`stdout` / `stderr`), output gambar (PNG/JPEG dari matplotlib/PIL), dan traceback error.
  - Tombol **Stop** (interrupt kernel) dan **Restart kernel**.
  - Panel **Job 24/7** dengan status, log, dan info auto-resume.
- **Tab File**: menjelajah `/content`, membuat folder, mengunggah berkas dari perangkat (maks. 100 MB per unggahan), mengunduh ke folder `Download/Colab Pribadi`, menghapus, serta pratinjau teks (maks. 8 MB, ditampilkan 200.000 byte pertama) dan gambar.
- **Tab Pengaturan**: info akun & logout, switch foreground service, switch auto-resume, path checkpoint, info Client ID / Redirect URI, dan penjelasan batasan 24/7.
- **Foreground service** bertipe `specialUse` (Android 14+) agar proses aplikasi tetap hidup saat eksekusi atau job berjalan di latar belakang.
- **Job 24/7 best-effort**: skrip dijalankan detached di kernel Colab, log dan kode keluar diambil lewat HTTPS, checkpoint dicadangkan otomatis ke perangkat, dan bila runtime hilang aplikasi membuat runtime baru lalu menjalankan ulang skrip dari checkpoint.

---

## Batasan penting

- **Bukan jaminan 24/7.** Google Colab dapat menghentikan runtime yang idle (sekitar 90 menit) dan membatasi masa hidup runtime (sekitar 12 jam untuk Free, 24 jam untuk Pro). Aplikasi **tidak** memalsukan aktivitas untuk menembus batas tersebut. Untuk 24/7 sungguhan, gunakan Compute Engine / Cloud Run / VM berbayar.
- **Kuota dan eligibility** runtime mengikuti akun Anda. Di tier Free umumnya hanya boleh ada satu runtime aktif.
- **Mode job detached hanya menangkap log teks** (`stdout`/`stderr`). Grafik/gambar tidak tersedia dalam mode job; gunakan eksekusi interaktif untuk output grafik. `input()` tidak didukung di mode job.
- **Runtime harus pernah siap** dan akun harus pernah menyetujui Terms of Service Colab di <https://colab.research.google.com>.
- **OAuth consent screen berstatus Testing** membatasi refresh token hanya 7 hari. Untuk pemakaian jangka panjang, publikasikan consent screen ke Production atau gunakan mode Internal (Google Workspace).

---

## Kebutuhan

- **Android Studio** Ladybug (2024.2) atau lebih baru, atau Gradle 8.9 + JDK 17 untuk build dari terminal.
- **Android SDK Platform 35** dan Build-Tools yang sesuai (diunduh otomatis oleh Android Studio / Gradle bila `sdk.dir` tersedia).
- Perangkat Android 8.0+ (minSdk 26). Disarankan perangkat fisik dengan browser (Chrome) terpasang untuk alur login OAuth.
- Akun Google yang bisa memakai Google Colab.
- Proyek di Google Cloud Console untuk membuat OAuth Client ID Android.

---

## Persiapan Google Cloud (wajib)

Semua langkah berikut dilakukan sekali di [Google Cloud Console](https://console.cloud.google.com/).

### 1. Buat / pilih proyek

Buat proyek baru (misalnya `Colab Pribadi`) atau pilih proyek yang sudah ada.

### 2. Aktifkan Colab API

Buka **APIs & Services → Library**, cari **Colab API** (`colaboratory.googleapis.com`), lalu klik **Enable**.

Atau lewat `gcloud`:

```bash
gcloud services enable colaboratory.googleapis.com --project=NamaProyekAnda
```

### 3. Atur OAuth consent screen

Buka **APIs & Services → OAuth consent screen**.

1. Pilih **External** (atau **Internal** bila memakai Google Workspace).
2. Isi nama aplikasi, email dukungan, dan email developer.
3. Pada langkah **Scopes**, tambahkan secara manual:
   - `https://www.googleapis.com/auth/colaboratory`
   - `openid`
   - `email`
4. Pada langkah **Test users**, tambahkan akun Google yang akan memakai aplikasi (wajib selama status masih **Testing**).
5. Simpan.

Catatan:

- Selama status **Testing**, refresh token Google hanya berlaku **7 hari**; setelah itu Anda perlu login ulang. Untuk pemakaian jangka panjang, publikasikan aplikasi ke **Production** (Google dapat meminta verifikasi untuk scope sensitif) atau gunakan tipe **Internal** bila akun Anda di Google Workspace.
- Jika muncul error akses saat memakai Colab API, pastikan akun Anda sudah pernah membuka <https://colab.research.google.com> dan menyetujui Terms of Service Colab.

### 4. Buat Android OAuth Client ID

Buka **APIs & Services → Credentials → Create Credentials → OAuth client ID**.

- **Application type**: `Android`
- **Package name**: `com.colabpribadi.app`
- **SHA-1 certificate fingerprint**: sidik jari sertifikat yang dipakai untuk menandatangani APK.

Untuk mendapatkan SHA-1 debug:

```bash
cd colab-pribadi
./gradlew signingReport
```

Salin nilai `SHA1` pada varian `debug`. Untuk build release, gunakan SHA-1 dari keystore rilis Anda (atau buat OAuth client terpisah untuk tiap SHA-1).

### 5. Aktifkan custom URI scheme

Masih di halaman OAuth client Android yang baru dibuat:

1. Buka **Advanced settings** (atau panel detail client).
2. Aktifkan **Enable custom URI scheme**.
3. Simpan.

AppAuth memakai redirect URI berbentuk custom scheme:

```
com.googleusercontent.apps.<PREFIX_CLIENT_ID>:/oauth2redirect
```

Jika opsi ini tidak diaktifkan, Google akan menolak login dengan error seperti `invalid_request` / `redirect_uri_mismatch`. Anda **tidak perlu** memasukkan redirect URI secara manual di Console; nilainya diturunkan otomatis dari Client ID dan bisa dilihat di layar login / tab Pengaturan aplikasi.

### 6. Salin Client ID

Salin **Client ID** Android yang diakhiri `.apps.googleusercontent.com`. Anda akan menempelkannya ke `gradle.properties` pada langkah berikut.

---

## Konfigurasi proyek

Client ID dikonfigurasi saat **build time** (bukan di dalam aplikasi) karena manifest Android harus mendaftarkan custom URI scheme secara statis.

Edit `colab-pribadi/gradle.properties`:

```properties
COLAB_CLIENT_ID=123456789012-abcdefghijklmnopqrstuvwxyz123456.apps.googleusercontent.com
```

Nilai harus diakhiri `.apps.googleusercontent.com`; jika tidak, build akan gagal dengan pesan yang jelas. Alternatif tanpa mengubah berkas:

```bash
./gradlew assembleDebug -PCOLAB_CLIENT_ID=123456789012-....apps.googleusercontent.com
```

Dari Client ID tersebut, `app/build.gradle.kts` otomatis:

- menurunkan `appAuthRedirectScheme` = `com.googleusercontent.apps.<prefix>` untuk manifest AppAuth;
- mengisi `BuildConfig.CLIENT_ID` dan `BuildConfig.REDIRECT_SCHEME`.

Jangan commit Client ID Anda ke repositori publik jika tidak ingin membagikannya; `.gitignore` sudah mengecualikan berkas build dan lokal.

### Mengubah nama paket?

Jika Anda mengganti `applicationId` / `namespace` (default `com.colabpribadi.app`), Anda harus:

1. Mengubah `namespace`, `applicationId` di `app/build.gradle.kts` (dan nama paket Kotlin bila perlu).
2. Membuat Android OAuth client baru di Google Cloud dengan package name baru + SHA-1 yang sama.
3. Memasukkan Client ID baru ke `gradle.properties`.

---

## Build dan menjalankan

### Android Studio

1. Buka folder `colab-pribadi` sebagai proyek.
2. Tunggu sinkronisasi Gradle selesai (Android Studio akan memakai JDK 17 bawaan).
3. Pastikan `COLAB_CLIENT_ID` sudah terisi di `gradle.properties`.
4. Hubungkan perangkat (USB debugging aktif) dan tekan **Run**.

### Terminal

```bash
cd colab-pribadi
# Pastikan JAVA_HOME mengarah ke JDK 17 dan ANDROID_HOME/ANDROID_SDK_ROOT sudah diatur,
# atau buat file local.properties berisi: sdk.dir=/path/ke/Android/Sdk
./gradlew assembleDebug
```

APK debug dihasilkan di:

```
app/build/outputs/apk/debug/app-debug.apk
```

Pasang ke perangkat:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Build release:

```bash
./gradlew assembleRelease
```

Untuk release, daftarkan SHA-1 sertifikat release Anda di Android OAuth client (bisa memakai client yang sama bila package sama dan Google mengizinkan beberapa SHA-1 per client, atau buat client Android kedua lalu gunakan Client ID-nya saat build).

---

## Cara memakai aplikasi

1. **Login**: buka aplikasi, pastikan Client ID dan Redirect URI tampil, lalu tekan **Masuk dengan Google**. Browser akan terbuka; pilih akun dan setujui scope Colab. Setelah redirect, aplikasi kembali dan menampilkan tab Runtime.
   - Jika browser tidak kembali otomatis, buka kembali aplikasi; hasil login tetap diproses.
2. **Runtime**:
   - Periksa kartu langganan (Free/Pro/Pro+).
   - Pilih spesifikasi yang tersedia lalu tekan **Buat**. Pembuatan runtime bisa memakan waktu hingga beberapa menit (aplikasi mem-poll operasi Colab API).
   - Runtime yang sudah ada bisa dipilih dengan **Pilih & hubungkan**. Status **Terhubung** berarti `connectionInfo` (URL proxy + token) sudah didapat.
   - Tombol **Hapus** menghentikan runtime; kode, berkas di `/content`, dan job yang berjalan di runtime itu akan hilang.
3. **Kode**:
   - Tulis kode Python atau pilih chip **Contoh grafik** / **Contoh job 24/7**.
   - Tekan **Jalankan** untuk eksekusi interaktif. Output teks mengalir langsung; grafik matplotlib tampil sebagai gambar.
   - **Stop** mengirim interrupt ke kernel. **Restart kernel** mematikan semua state Python di memori (berkas di `/content` tetap ada).
   - Eksekusi interaktif dan Job 24/7 tidak dapat berjalan bersamaan pada satu runtime dari aplikasi ini.
4. **File**:
   - Jelajahi `/content`, ketuk folder untuk masuk, ketuk berkas teks/gambar untuk pratinjau.
   - **Folder** membuat direktori baru di folder aktif; **Unggah** memilih berkas dari perangkat (maks. 100 MB per unggahan).
   - Ikon unduh menyimpan berkas ke `Download/Colab Pribadi` (Android 10+) atau folder penyimpanan aplikasi (Android 8–9). Ikon hapus menghapus permanen.
5. **Pengaturan**:
   - **Foreground service** (default aktif): menampilkan notifikasi status dan menjaga proses tetap hidup saat eksekusi/job berjalan. Di Android 13+, izinkan notifikasi saat diminta.
   - **Auto-resume** dan **Path checkpoint** untuk job 24/7 (hanya bisa diubah saat tidak ada job aktif).
   - Info akun, Client ID, Redirect URI, serta tombol **Keluar**.

---

## Mode Job 24/7 best-effort

### Cara kerja

1. Saat Anda menekan **Mulai Job**, kode diunggah ke `/content/.colabpribadi/job.py`.
2. Sebuah wrapper dijalankan di kernel Colab secara detached. Wrapper:
   - mengarahkan `stdout`/`stderr` ke `/content/.colabpribadi/job.log`;
   - mengeksekusi skrip Anda;
   - menangkap exception dan `SystemExit`;
   - menulis kode keluar secara atomik ke `/content/.colabpribadi/job.exit`.
3. Aplikasi menutup WebSocket setelah kernel mulai mengeksekusi, lalu memantau lewat HTTPS:
   - membaca tambahan log dengan HTTP Range;
   - memeriksa `/content/.colabpribadi/job.exit` untuk mengetahui job selesai;
   - memeriksa status kernel (`execution_state`).
4. **Checkpoint**: bila path checkpoint (default `.colabpribadi/checkpoint`, relatif terhadap `/content`) ada dan berubah, aplikasi mengunduhnya ke perangkat (`job_checkpoint.bin`).
5. **Auto-resume** (bila aktif):
   - Bila kernel mati atau runtime hilang (HTTP 404 dari Colab API), aplikasi mencoba membuat runtime baru dengan spesifikasi yang sama (lihat batas kuota; aplikasi menunggu dan mencoba lagi berkala).
   - Checkpoint terakhir diunggah kembali ke runtime baru, lalu wrapper dijalankan ulang.
   - Skrip Anda **harus membaca checkpoint** agar melanjutkan dari langkah terakhir, bukan mengulang dari awal.
6. **Foreground service** menjaga proses aplikasi tetap hidup agar pemantauan berjalan. Jika proses aplikasi dimatikan paksa, service akan mencoba restart (sticky) dan menyambung ulang pemantauan; membuka kembali aplikasi juga menyambung ulang pemantauan.

### Aturan penting untuk skrip job

- Tulis checkpoint secara **atomik** agar tidak rusak bila runtime dihentikan di tengah penulisan:

```python
import json, os

CKPT = "/content/.colabpribadi/checkpoint"   # default; sama dengan path di Pengaturan
state = {"step": 0}
if os.path.exists(CKPT):
    with open(CKPT) as f:
        state = json.load(f)

for step in range(state["step"], 100):
    # ... lakukan pekerjaan ...
    state["step"] = step + 1
    tmp = CKPT + ".tmp"
    with open(tmp, "w") as f:
        json.dump(state, f)
    os.replace(tmp, CKPT)   # atomik
```

- Gunakan `print(..., flush=True)` atau jalankan Python dengan `-u` agar log cepat terlihat (wrapper membuka log dengan buffering baris, tetapi flush eksplisit lebih aman).
- Job detached tidak mendukung `input()`, `getpass`, atau output grafik. Untuk grafik, gunakan eksekusi interaktif.
- Log job ada di `/content/.colabpribadi/job.log` dan direset setiap kali skrip dijalankan ulang. Riwayat log dari sesi sebelumnya tetap terlihat di panel log aplikasi (ditambah penanda `[HH:mm:ss]`).
- Jangan gunakan path internal `.colabpribadi/job.py`, `.colabpribadi/job.log`, atau `.colabpribadi/job.exit` sebagai checkpoint.
- Path checkpoint harus relatif terhadap `/content` tanpa segmen `.` / `..`.

### Batas yang tidak bisa dilampaui aplikasi

- Reclaim runtime idle oleh Colab (sekitar 90 menit tanpa eksekusi).
- Batas masa hidup runtime (sekitar 12 jam Free, 24 jam Pro).
- Kuota pembuatan runtime / GPU dan kebijakan akun.
- Pembatasan background Android (penghemat baterai, force stop manual, reboot perangkat).
- Jika akun belum pernah menyetujui ToS Colab atau OAuth consent screen masih Testing dan refresh token sudah kedaluwarsa (7 hari), job akan berhenti dengan pesan sesi tidak valid sampai Anda login ulang.

Aplikasi ini **tidak** mengirim ping palsu, mengetik kode otomatis, atau memakai cara lain untuk mengelabui mekanisme reclaim Colab.

---

## Pemecahan masalah

| Gejala | Penyebab umum & solusi |
|---|---|
| Layar login menampilkan "COLAB_CLIENT_ID belum diisi" | Isi `COLAB_CLIENT_ID` di `gradle.properties`, lalu sync/rebuild ulang APK. |
| Browser menampilkan `Error 400: invalid_request` / `redirect_uri_mismatch` | Custom URI scheme belum diaktifkan di Android OAuth client (Credentials → client → Advanced settings), atau Client ID di `gradle.properties` bukan milik Android client tersebut. |
| Login gagal dengan akses ditolak / `invalid_client` / error SHA-1 | Package name (`com.colabpribadi.app`) atau SHA-1 di Android OAuth client tidak cocok dengan APK yang terpasang. Jalankan `./gradlew signingReport`, cocokkan SHA-1, dan pastikan APK di-build ulang dengan Client ID yang sama. |
| "Tidak ada browser yang dapat membuka halaman login Google" | Perangkat tidak punya browser/Custom Tabs. Pasang Chrome atau browser lain, lalu coba lagi. |
| Setelah login muncul "Akses ditolak Google Colab" / error 403 / `FAILED_PRECONDITION` | Colab API belum diaktifkan di proyek Cloud; scope `colaboratory` belum disetujui; akun belum terdaftar sebagai Test user; atau akun belum pernah membuka `colab.research.google.com` dan menyetujui ToS. |
| Login berhasil tetapi 7 hari kemudian muncul "Sesi login Google tidak valid" | Refresh token Testing mode kedaluwarsa. Keluar lalu login lagi, atau publikasikan OAuth consent screen ke Production / gunakan mode Internal. |
| "Runtime tidak ditemukan" saat menjalankan kode | Runtime sudah dihentikan Colab (idle/kedaluwarsa) atau dihapus. Muat ulang tab Runtime, buat runtime baru, lalu pilih & hubungkan. |
| Pembuatan runtime gagal dengan pesan permintaan tidak dapat diproses | Kuota habis, spesifikasi tidak eligible, atau masih ada runtime aktif lain (terutama tier Free: hanya satu runtime). Hapus runtime lama terlebih dahulu. |
| Runtime sudah dibuat tetapi status "Belum terhubung" / "Runtime belum siap" | `connectionInfo` belum tersedia. Tunggu beberapa detik lalu tekan **Hubungkan ulang** atau muat ulang. |
| Job berstatus "Koneksi terganggu... Mencoba lagi" | Gangguan jaringan sementara; aplikasi mencoba ulang otomatis selama runtime masih ada. |
| Job berhenti dengan "Kernel berhenti atau di-restart..." | Kernel/runtime berhenti; bila auto-resume aktif aplikasi membuat runtime baru dan menjalankan ulang dari checkpoint. Pastikan skrip membaca checkpoint. |
| Job gagal "auto-resume nonaktif" | Aktifkan **Auto-resume** di tab Pengaturan sebelum memulai job. |
| Notifikasi foreground service tidak muncul | Berikan izin notifikasi untuk aplikasi (Android 13+: Pengaturan aplikasi → Notifikasi). |
| Job/eksekusi berhenti saat layar mati atau aplikasi di latar belakang | Matikan optimasi baterai untuk Colab Pribadi di pengaturan sistem (khususnya Android buatan OEM tertentu), dan biarkan foreground service aktif. Beberapa merek tetap dapat menghentikan proses di latar belakang. |
| Pratinjau berkas ditolak | Pratinjau dibatasi untuk gambar dan teks maks. 8 MB. Gunakan tombol unduh untuk berkas lain. |
| Unggahan gagal / terlalu besar | Unggahan dari aplikasi dibatasi 100 MB. Untuk berkas lebih besar, unggah lewat browser Colab atau chunk dari dalam notebook. |

---

## Struktur proyek

```
colab-pribadi/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties                 # COLAB_CLIENT_ID (wajib diisi)
├── gradlew / gradlew.bat / gradle/   # Gradle wrapper 8.9
└── app/
    ├── build.gradle.kts              # derivasi redirect scheme, BuildConfig, dependency
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml       # izin, MainActivity, AppAuth receiver, FGS specialUse
        ├── res/                      # string, tema gelap, ikon
        └── java/com/colabpribadi/app/
            ├── ColabApp.kt           # Application
            ├── AppContainer.kt       # injeksi dependensi manual
            ├── MainActivity.kt       # edge-to-edge, receiver OAuth, start login
            ├── api/ColabApi.kt       # REST Colab API v1beta (runtime, subscription, specs, operation)
            ├── auth/AuthRepository.kt# AppAuth + PKCE + refresh token
            ├── runtime/
            │   ├── Models.kt             # ActiveConnection, exception, ExecEvent
            │   ├── RuntimeManager.kt     # state runtime, polling operasi, cache connectionInfo
            │   ├── JupyterClient.kt      # kernel REST + WebSocket eksekusi
            │   ├── ContentsClient.kt     # Contents API, /files/, Range read, chunked upload
            │   ├── JobManager.kt         # job detached, monitoring, checkpoint, auto-resume
            │   └── ForegroundServiceController.kt
            ├── service/ColabForegroundService.kt
            ├── settings/SettingsStore.kt
            ├── util/ErrorMapper.kt       # pesan error berbahasa Indonesia
            └── ui/
                ├── AppRoot.kt            # navigasi bawah + izin notifikasi
                ├── AppViewModel.kt       # state & aksi UI
                ├── LoginScreen.kt
                ├── RuntimeScreen.kt
                ├── CodeScreen.kt
                ├── FilesScreen.kt
                ├── SettingsScreen.kt
                ├── Components.kt
                └── theme/Theme.kt
```

### Catatan teknis singkat

- **Colab API**: `GET v1beta/subscription`, `GET v1beta/runtimespecs`, `GET v1beta/runtimes`, `GET v1beta/{runtime}`, `POST v1beta/runtimes?requestId=<uuid>`, `GET v1beta/{operation}`, `DELETE v1beta/{runtime}?allowMissing=true` dengan header `Authorization: Bearer <access token>`.
- **Runtime proxy**: setiap permintaan ke `connectionInfo.url` menyertakan header `X-Colab-Runtime-Proxy-Token: connectionInfo.token`. Token proxy berlaku sekitar 1 jam dan di-refresh otomatis (API dipanggil ulang bila proxy membalas 401/403 atau token mendekati kedaluwarsa).
- **Eksekusi**: WebSocket ke `api/kernels/{id}/channels?session_id=...` dengan frame JSON Jupyter legacy; output di-stream sampai status kernel `idle`.
- **Dependensi utama**: Kotlin 2.0.21, AGP 8.7.3, Compose BOM 2024.12.01, Material 3, AppAuth 0.11.1, OkHttp 4.12.0, kotlinx.serialization 1.7.3, Coroutines 1.9.0. Tanpa Coil (gambar base64 didekode dengan `BitmapFactory`).

---

## Privasi dan keamanan

- Token OAuth (access, refresh, ID token) disimpan di `SharedPreferences` privat aplikasi (`colab_auth`). `android:allowBackup="false"` mencegah pencadangan otomatis.
- Aplikasi tidak mengirim data ke server selain Google APIs resmi (`accounts.google.com`, `oauth2.googleapis.com`, `colaboratory.googleapis.com`, dan runtime proxy milik runtime Colab Anda).
- Tidak ada analytics, iklan, atau crash reporter pihak ketiga.
- Berkas checkpoint job disimpan di penyimpanan privat aplikasi (`filesDir/job_checkpoint.bin`).
- Logout menghapus state OAuth dari perangkat dan menghentikan job yang sedang dipantau; runtime dan berkas di akun Colab tidak dihapus otomatis.
- Jangan membagikan APK yang sudah tertanam Client ID Anda tanpa mempertimbangkan siapa yang bisa memakainya; pertimbangkan membuat Client ID terpisah per lingkungan (debug/release).
