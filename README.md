# Bunker Helper (Android)

Aplikasi Android untuk game bunker di Roblox, versi Android dari Auto Key Presser (Windows). Semua dipakai **dari dalam game** lewat panel melayang.

**4 fitur, masing-masing nyala / mati sendiri:**

| Fitur | Yang dilakukan |
|---|---|
| **Auto tap** | Mengetuk titik **A1..A5** berulang. Bergantian (A1, lalu A2, ...) atau bersamaan. Jeda, lama tekan, dan batas jumlah ketukan bisa diatur. |
| **Tahan** | Menahan jari di titik **H1..H3** terus (misalnya tombol jalan). Bisa jalan bersamaan dengan auto tap dan aturan. |
| **Aturan 1** | Saat tulisan (mis. "Enter Bunker") **muncul**: ketuk **di samping tulisan** (bawaan, supaya bekas ketukan tidak menutupi tulisannya), di tengah tulisan, atau di titik **T1..T3**. Sekali per kemunculan atau berulang. Bisa dipastikan dulu (2x terbaca) supaya tidak salah ketuk. |
| **Aturan 2** | Saat tulisan (mis. "Enter/Exit Bunker") **hilang** cukup lama: ketuk titik **Q** (tombol skill Bunker). Q diketuk terus (dengan jeda) sampai tulisannya terlihat lagi, jadi tetap jalan setelah mati / respawn. Batas ketukan dan pengaman bisa diatur kalau perlu. |

**Juga ada:**

- **Panel 4 kartu:** hijau = jalan, oranye = menunggu / jeda, abu-abu = mati. Ketuk kartu untuk nyala / mati (HP bergetar sedikit).
- **Indikator kecil:** tombol **—** mengecilkan panel jadi bar titik-titik (Tap, Tahan, A1, A2) yang selalu di atas game. Ketuk bar untuk **menu cepat** (nyala / mati tiap fitur tanpa membuka panel).
- **Abaikan bacaan sesaat setelah mengetuk:** bekas ketukan yang menutupi tulisan tidak dianggap "tulisan hilang".
- **Hanya saat game aktif:** semua fitur jeda saat Anda pindah ke aplikasi lain, lalu lanjut sendiri saat kembali ke Roblox.
- **Jeda saat karakter mati:** auto tap dan tahan berhenti sementara saat layar mati / spectating terlihat.
- **Profil:** simpan beberapa pengaturan berbeda (titik, area, teks, waktu) dan pindah dengan cepat.
- **Catatan kejadian:** apa yang diketuk, kapan, dan kenapa (di panel: Lainnya, dan di aplikasi).

**Hemat baterai:** hanya area pilihan (kotak kuning) yang dibaca, OCR dilewati kalau tidak ada tombol hijau atau area tidak berubah, dan layar tidak dibaca saat game tidak aktif.

---

## 1. Membuat APK lewat GitHub

1. Tab **Actions**: build berjalan otomatis setiap ada perubahan, sekitar 1–6 menit.
2. Kalau centang hijau: unduh **BunkerHelper-apk** di bagian Artifacts, ekstrak, lalu kirim `app-debug.apk` ke HP.
3. Kalau gagal dengan error **429 Too Many Requests**: klik **Re-run all jobs**. Kalau errornya lain, kirim log-nya ke Claude.

> Mulai versi 12, semua APK ditandatangani dengan kunci tetap (`app/debug.keystore`), jadi versi baru bisa langsung dipasang menimpa versi lama dan pengaturan tidak hilang.
> Pindah dari versi 11 atau lebih lama: hapus dulu aplikasi lama (kuncinya masih berbeda).
>
> Kunci ini hanya kunci debug dan ikut tersimpan di repo publik. Jangan pakai kunci yang sama untuk aplikasi yang diterbitkan di Play Store.

## 2. Persiapan (sekali saja)

Buka aplikasi **Bunker Helper**. Bagian **Persiapan** menunjukkan ✓ / ✗ untuk setiap langkah:

1. **Aksesibilitas:** tekan *Buka Aksesibilitas*, lalu nyalakan **Bunker Helper (ketuk otomatis)**.
   Kalau tidak bisa (abu-abu / "setelan terbatas"): tekan *Izinkan setelan terbatas*, lalu titik tiga di kanan atas, pilih **Izinkan setelan terbatas**, lalu coba lagi.
2. **Notifikasi:** izinkan, supaya ada tombol *Tampilkan panel* dan *Stop semua* di notifikasi.
3. **Tombol cepat:** tekan *Tambah tombol cepat ke panel notifikasi* (Android 13+), atau tambahkan manual lewat edit panel notifikasi.

## 3. Bermain

1. Buka Roblox.
2. Tarik layar dari atas, lalu ketuk **Bunker Helper**. Panel muncul di atas game.
3. Pertama kali saja: ketuk **Atur titik & area** (panel disembunyikan, muncul toolbar kecil di atas):
   - **kotak kuning (Area 1):** tutupi tombol hijau Enter/Exit Bunker (tarik sudut kanan-bawah untuk mengubah ukuran),
   - **A biru:** tempat auto tap, **H ungu:** tempat yang ditahan, **Q merah:** tombol skill Bunker, **T hijau:** hanya kalau Aturan 1 diatur untuk mengetuk titik,
   - butuh lebih banyak titik? Di toolbar pilih A / H / T / Q, lalu **+** / **−**,
   - lalu tekan **Selesai**.
4. Ketuk kartu fitur yang mau dinyalakan. Aturan 1 / 2 meminta izin rekam layar di atas game: pilih **Seluruh layar**.
5. Tombol **—** mengecilkan panel menjadi bar indikator. Ketuk bar untuk menu cepat (di sana juga ada tombol **Panel**), atau tahan dan geser untuk memindahkannya. Tombol **✕** menghentikan semuanya dan menutup panel.

Pengaturan lengkap setiap fitur (teks, jeda, mode, profil, area 2, dll) ada di aplikasi.

## Catatan

- Jangan letakkan panel atau bar indikator di atas tombol yang harus diketuk.
- Ada titik / lingkaran putih di tempat ketukan? Matikan **Tampilkan ketukan** dan **Lokasi penunjuk** di Opsi pengembang.
- Layar HP harus menyala dan Roblox harus terbuka di depan.
- **Tahan:** saat Anda sendiri menyentuh layar (termasuk panel), jari tahan dilepas dulu dan baru ditahan lagi 2 detik setelah Anda berhenti menyentuh, supaya sentuhan Anda (dan tombol panel) tetap bisa dipakai.
- **Aturan 2:** Q hanya **diketuk** singkat (maks 300 ms), karena menahan Q di game menghapus bunker. Tombol merah "Exit Bunker" (di dalam bunker) juga dibaca, jadi bunker tidak dianggap hilang saat Anda di dalamnya.
- Kalau tulisan tidak terbaca: buka aplikasi, lalu **Lanjutan > Yang dilihat aplikasi**. Gambar tombolnya harus terlihat tegak.
- Sebagian game melarang auto clicker. Gunakan dengan risiko sendiri.
