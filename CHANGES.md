# Perubahan dari versi sebelumnya

Project ini sebelumnya hanya berisi file source Kotlin/Python tanpa file
proyek Gradle pendukung, sehingga **tidak bisa di-build sama sekali**. Semua
yang di bawah ini sudah diperbaiki/ditambahkan.

## Scaffolding (tadinya tidak ada — bikin project tidak bisa dibuild)

- `settings.gradle.kts`, root `build.gradle.kts`, `gradle.properties`
- Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/*`) — pin ke
  Gradle 8.7 + Android Gradle Plugin 8.6.1 + Kotlin 1.9.24, kombinasi yang
  saling kompatibel
- Folder `brigde/` (typo) diganti jadi `bridge/`
- Folder source Kotlin dipindah dari `com/example/chessoverlay/` ke
  `com/matcha/chessoverlay/` supaya cocok dengan `namespace`/`applicationId`
  di `build.gradle.kts` dan `package` di tiap file `.kt` (sebelumnya path
  folder dan package declaration tidak sinkron)
- Ikon app (`mipmap-*`, adaptive icon) — desain orisinal (papan catur +
  kuda sederhana), bukan tiruan logo aplikasi lain
- `res/values/themes.xml`, `res/values/colors.xml` (+ varian dark mode),
  `res/layout/activity_main.xml`
- `.gitignore`

## Bug fungsional yang diperbaiki

**`FenReader.kt` — bug paling serius:** sebelumnya FEN yang dikirim ke
Stockfish **selalu hardcode** `"... w KQkq - 0 1"`, artinya engine selalu
dianggap seolah giliran putih jalan dan semua hak rokade masih utuh, apa pun
posisi sebenarnya. Ini bisa membuat saran langkah dari Stockfish salah total.
Sekarang:
- Giliran jalan dibaca dari petunjuk teks di layar (mis. "White to move"),
  dengan penanda eksplisit `turnWasGuessed` kalau tidak terbaca dan terpaksa
  pakai fallback, supaya tidak diam-diam salah tanpa pemberitahuan
- Hak rokade disimpulkan dari posisi raja/benteng saat ini (konservatif),
  bukan di-hardcode selalu lengkap
- Validasi posisi minimum (harus ada tepat satu raja putih & satu raja
  hitam) sebelum FEN dikirim ke engine, supaya papan yang belum selesai
  dimuat tidak menghasilkan FEN sampah

**`ChessAccessibilityService.kt`:** regex pencocokan label kotak sebelumnya
terlalu kaku (`"a8 white queen"` persis) dan akan gagal pada variasi umum
seperti tanda koma atau kapitalisasi berbeda. Sekarang lebih toleran, dan
traversal node di-"recycle" dengan aman untuk device lama (di bawah API 33).

**`OverlayService.kt`:**
- Sebelumnya menganalisis ulang **otomatis tiap 1.2 detik tanpa henti** —
  cocok untuk live-assist, tidak cocok untuk alat review. Sekarang
  bubble overlay bisa **digeser** dan **di-tap untuk menganalisis posisi
  saat itu juga**, sesuai alur "buka posisi yang mau direview, lalu tap
  untuk analisis"
- Ditambahkan `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE` di Manifest,
  yang **wajib** ada di Android 14 (API 34) untuk foreground service
  bertipe `specialUse` — tanpa ini service akan ditolak sistem di Android 14
- Pesan error yang jelas kalau Accessibility Service belum aktif, papan
  tidak terbaca, atau posisi tidak valid — bukan cuma "Engine err" generik

**`MainActivity.kt`:**
- Menambahkan permintaan izin `POST_NOTIFICATIONS` saat runtime (wajib di
  Android 13+, sebelumnya tidak diminta sama sekali)
- Tombol langsung ke halaman pengaturan Accessibility (sebelumnya user harus
  cari sendiri di menu Settings)
- Field alamat Stockfish bridge yang bisa diisi sendiri dan tersimpan
  (sebelumnya hardcoded ke `127.0.0.1`, padahal bridge biasanya jalan di PC
  terpisah, bukan di HP)
- Pengecekan status (accessibility aktif/tidak, izin overlay aktif/tidak)
  ditampilkan di layar, bukan baru ketahuan setelah overlay gagal jalan

**`StockfishClient.kt`:** penanganan error response lebih baik (pesan dari
bridge ikut ditampilkan), endpoint `/health` untuk cek bridge hidup atau
tidak.

**`stockfish_bridge.py`:**
- Parsing baris UCI sebelumnya pakai satu regex besar yang rapuh terhadap
  field tambahan (`upperbound`, `wdl`, dll) yang disisipkan Stockfish di
  antara `score` dan `pv`. Diganti dengan parsing berbasis token yang jauh
  lebih tahan terhadap variasi output UCI
- Sebelumnya kalau binary Stockfish tidak ditemukan di `STOCKFISH_PATH`,
  **seluruh server gagal start tanpa pesan jelas** (crash saat import
  modul). Sekarang server tetap jalan dan endpoint `/health` melaporkan
  error-nya dengan jelas
- Sebelumnya kalau proses Stockfish macet/crash, `queue.get()` bisa
  **hang selamanya** dan menyumbat semua request berikutnya. Sekarang ada
  timeout di setiap titik tunggu
- Endpoint `/health`, `requirements.txt`, dan `README.md` cara pakai
  ditambahkan
- Graceful shutdown proses Stockfish saat server dimatikan

## Penyesuaian untuk use case "review pasca-game"

Sesuai konfirmasi bahwa alat ini untuk **mereview posisi/game yang sudah
selesai** (bukan bantuan diam-diam saat game masih berlangsung), seluruh
teks UI, deskripsi accessibility service, dan alur kerja (tap-to-analyze,
bukan auto-loop tiap detik) disesuaikan supaya jelas ini adalah alat review.
Pakai alat ini untuk memberi saran langkah secara real-time saat game lawan
masih berjalan biasanya melanggar aturan fair-play situs catur (chess.com
dan sejenisnya secara eksplisit melarang bantuan engine saat game rated
berlangsung) — jadi pembatasan ke "review pasca-game" ini bukan cuma soal
UX, tapi juga supaya penggunaan alat ini tidak melanggar ketentuan layanan
situs yang disebut.

## Keterbatasan verifikasi

Project ini disusun dan diperiksa dengan teliti (XML divalidasi well-formed,
semua referensi `R.id`/`R.string`/`R.layout`/dll dicocokkan manual satu per
satu, sintaks Python divalidasi + diuji unit untuk fungsi parsing UCI), tapi
**belum berhasil di-compile jadi APK sungguhan** di lingkungan kerja saat
perbaikan ini dibuat, karena dua keterbatasan infrastruktur yang di luar isi
project ini:

1. Tidak ada Android SDK terpasang di lingkungan tersebut
2. Lingkungan itu tidak bisa mengakses internet ke Google Maven/Gradle
   services (tempat Android Gradle Plugin & dependency lain di-download)

Rekomendasi: buka project ini di Android Studio (yang sudah punya SDK dan
akses internet penuh) dan jalankan sync Gradle pertama kali di sana. Kalau
ada error build yang muncul di titik itu, itu kemungkinan besar cuma soal
versi SDK/Gradle yang perlu disesuaikan dengan versi Android Studio yang
dipakai (gampang diperbaiki lewat "Upgrade Gradle" prompt otomatis), bukan
bug struktural seperti yang ada sebelumnya.
