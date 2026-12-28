# One UI Volume 10.1

- **Anti Mabok**: titik di tepi layar bergerak mengikuti gerak kendaraan (sensor gerak), bisa dinyalakan dari tile Panel Cepat
- Panel volume compact dengan 4 style: One UI 9, ColorOS 17, iOS 27, HyperOS 4
- Tema: Bawaan style / Dark / White / Liquid Glass / Custom (HEX)
- Tombol Jangan Ganggu (DND) dengan klik dan animasi, geser dari tepi layar, tombol volume fisik
- Hemat baterai: tanpa polling, sensor hanya aktif saat dibutuhkan, thread & animasi hanya jalan saat perlu

## Build
Upload zip proyek ke root repo, workflow `.github/workflows/build.yml` akan ekstrak dan build.
APK ada di Actions > run terbaru > Artifacts.
