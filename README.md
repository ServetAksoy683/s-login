# S-Login (v3.3.0) + Wild MC Store API

Giris (login) plugini + magaza modulu. Magaza kapaliysa plugin eskisi gibi calisir (`store.enabled: false`).

## Komutlar
`/sregister`, `/slogin`, `/spasswordreset`, `/schange`, `/sconfirm` (eskisi gibi)
`/sstore list | approve <id> | reject <id> | info <id> | reload` (yetkili)

## Magaza modulu
- Uygulamada giris: sunucuda `/sregister` ile kayit olmus oyuncular (ayni hesap/sifre).
- Siparis odenince urunler oyuncunun **envanterine** eklenir; cevrimdisiysa giris yaptiktan sonra teslim edilir.
- Odeme: **Kart** (PayTR, gercek odeme sayfasi; kart bilgisi sunucudan gecmez) ve **Elden odeme**
  (siparis "onay bekliyor" olur, adminlere oyunda bildirim gider, `/sstore approve <id>` ile onaylayinca teslim edilir).
- Urunler `plugins/S-Login/products.yml` icinde (esya + konsol komutu); degisince `/sstore reload`.
- Siparisler `orders.yml` icinde. Admin icin API hazir: `GET /api/admin/orders`, `POST /api/admin/orders/<id>/approve|reject`.

## Kurulum
1. `config.yml` -> `store.enabled: true`, `store.port` (hosting panelinden ek port gerekir), `store.public-url`.
2. **HTTPS sart** (sifre bu baglantidan gecer): Cloudflare Tunnel / ters vekil kullan, `store.trust-proxy: true`.
3. Kart icin: `store.card.provider: paytr` + PayTR anahtarlari; PayTR panelinde Bildirim URL = `<public-url>/api/paytr/callback`.
   Denemek icin `provider: mock` (SADECE test: odeme yapmadan "odendi" sayar).
4. Uygulamada "Sunucu API adresi" alanina `store.public-url` degerini yaz.

## Guvenlik
- Sifreler SHA-256(tuz+sifre) olarak `accounts.yml`'de; API girisinde 10 dk icinde 5 hatali denemeden sonra kilit.
- Siparis tutari her zaman sunucuda hesaplanir (istemciye guvenilmez), PayTR bildirimleri HMAC ile dogrulanir.

## v1.3.0
- Yonetici paneli (uygulamada, sadece admin hesabinda): urun/kategori ekle-duzenle-sil, resim yukle, teslimat komutu.
- Bakiye (sikke): urun fiyati "Bakiye" secilirse oyuncunun oyundaki parasindan (Vault/Essentials) duser; uygulamada bakiye gorunur.
- Teslimat komutlarinda %player% ve %amount%; rutbe grubu alani (LuckPerms).
- Towny harita adresi uygulamada tam ekran gosterilir (products.yml -> worlds -> url).

## v3.3.0

- Yönetici: avatar ve çerçeve ekleme (PNG/JPG/WEBP/GIF), fiyat belirleme, mağazadan kaldırma ve geri getirme.
- Profil istatistikleri (toplam alışveriş, harcanan TL, etkinlik).
- Uygulama: yeni siyah-altın arayüz, Keşfet, yeni Battlepass ekranı.

## v3.2.0
- Profil, takip, karsilikli takiplesince sohbet, avatar ve cerceve magazasi (oyun ici bakiye), urun yorumlari ve satis sayisi.
- Asistan sepete urun onerir; satin alma yalnizca kullanici onaylayinca olur.
- Bu veriler `plugins/S-Login/social.json` dosyasinda (sohbet mesajlari dahil, sifrelenmeden) durur. Yedegini al.
- Gunluk giris `daily.yml` -> `end` tarihinde biter.
