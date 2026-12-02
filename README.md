# Bunker Helper (Android)

Aplikasi Android untuk game bunker di Roblox. Semua dipakai **dari dalam game**, tidak perlu keluar game.

- **Auto masuk bunker:** kalau tombol "Enter Bunker" muncul, aplikasi langsung mengetuknya.
- **Auto pasang bunker:** kalau tombol "Enter/Exit Bunker" hilang (bunker rusak), aplikasi mengetuk tombol skill Bunker (titik **Q**). Pengaman: baru aktif setelah bunker terlihat sekali, dan paling banyak 2x ketuk sampai bunker terlihat lagi (hemat gems).
- **Auto tap:** sekali tekan = mengetuk titik **A** terus-menerus, tekan lagi = berhenti.

Hemat baterai: hanya area kecil (kotak kuning) yang diperiksa, warna hijau dicek sekitar 10x per detik, dan OCR (pembaca teks, tanpa internet) hanya jalan saat tombol hijau muncul.

---

## 1. Membuat APK lewat GitHub

1. Unggah semua file ke repo GitHub. Folder `.github/workflows/build.yml` harus ada (kalau tidak ikut terunggah, buat lewat **Add file > Create new file**).
2. Tab **Actions**: build berjalan otomatis, sekitar 3–6 menit.
3. Kalau centang hijau: unduh **BunkerHelper-apk** di bagian Artifacts, ekstrak, lalu kirim `app-debug.apk` ke HP.
4. Kalau gagal dengan error **429 Too Many Requests**: klik **Re-run all jobs**. Kalau errornya lain, kirim log-nya ke Claude.

> Setiap APK hasil build baru ditandatangani dengan kunci yang berbeda. Hapus dulu versi lama sebelum memasang yang baru.

## 2. Persiapan (sekali saja)

Buka aplikasi **Bunker Helper**. Bagian **Persiapan** menunjukkan ✓ / ✗ untuk setiap langkah:

1. **Aksesibilitas:** tekan *Buka Aksesibilitas*, lalu nyalakan **Bunker Helper (ketuk otomatis)**.
   Kalau tidak bisa (abu-abu / "setelan terbatas"): tekan *Izinkan setelan terbatas*, lalu titik tiga di kanan atas, pilih **Izinkan setelan terbatas**, lalu coba lagi.
2. **Notifikasi:** izinkan, supaya ada tombol *Tampilkan panel* dan *Stop semua* di notifikasi.
3. **Tombol cepat:** tekan *Tambah tombol cepat ke panel notifikasi* (Android 13+), atau tambahkan manual lewat edit panel notifikasi.

## 3. Bermain

1. Buka Roblox.
2. Tarik layar dari atas, lalu ketuk **Bunker Helper**. Panel muncul di atas game.
3. Pertama kali saja: ketuk **Detail > Atur posisi & area**:
   - **kotak kuning:** tutupi tombol hijau Enter/Exit Bunker (tarik sudut kanan-bawah untuk mengubah ukuran),
   - **Q merah:** taruh di tombol skill **Bunker**,
   - **A biru:** taruh di tempat auto tap,
   - lalu tekan **Selesai**.
4. Tekan **AUTO BUNKER** (izin rekam layar akan diminta di atas game; pilih **Seluruh layar**) dan/atau **AUTO TAP**.
5. Tombol **—** memperkecil panel menjadi bulatan **H** (hijau = ada yang jalan). Ketuk bulatan untuk membuka panel lagi, atau tahan dan geser untuk memindahkannya.

Di **Detail** juga ada: nyala/mati *Masuk bunker* dan *Pasang bunker*, kecepatan auto tap (− / +), dan status lengkap.

## Catatan

- Jangan letakkan panel atau bulatan H di atas tombol yang harus diketuk.
- Layar HP harus menyala dan Roblox harus terbuka di depan.
- Kalau tulisan tidak terbaca: buka aplikasi, lalu **Pengaturan lanjutan > Yang dilihat aplikasi**. Gambar tombolnya harus terlihat tegak.
- Sebagian game melarang auto clicker. Gunakan dengan risiko sendiri.
