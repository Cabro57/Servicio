# Sürüm Notu Şablonu

Sürüm notu GitHub release açıklamasına Markdown olarak yazılır. Uygulama içinde güncelleme penceresi notu `ReleaseNotesView` ile HTML'e çevirip gösterir. Aynı metin GitHub'da da düzgün okunur.

Notun içine ham HTML yazmayın. Uygulama HTML'i kaçışlar ve düz metin olarak gösterir; bu bilinçli bir güvenlik tercihidir.

## Yapı

```markdown
## Servicio v2.18.0 — Tek cümlelik manşet

Bu sürümün ne getirdiğini 1–2 cümleyle anlatan giriş paragrafı.

### [Yeni] Özelliğin adı
- **Ne değişti:** kullanıcının göreceği sonuç, tek cümle.
- Ayrıntı ya da nasıl kullanılacağı (ör. **Ayarlar > Sistem > IMEI Sorgusu**).

### [İyileştirme] Ekran ya da akışın adı
- Daha önce nasıldı, artık nasıl.

### [Düzeltme] Sorunun görüldüğü yer
- Sorun neydi, artık ne oluyor.

> Not: güncellemeden önce bilinmesi gereken tek bir şey (ör. yeniden başlatma, ayar taşıma).
```

## Kurallar

- **Manşet:** `## Servicio vX.Y.Z — …` satırı. Uygulama sürüm önekini atar, çünkü pencere başlığı sürümü zaten gösterir. Kalan kısım büyük, kalın manşet olur. Manşeti kullanıcının kazancıyla yazın, teknik terimle değil.
- **Giriş paragrafı:** manşetten hemen sonraki ilk paragraf tam renkte gösterilir. Sonraki paragraflar soluk gösterilir. İsteğe bağlıdır, ama birden fazla bölümlü sürümde yazın.
- **Bölüm türü:** `###` başlığının başındaki köşeli parantez renkli küçük bir etiket olur. Türler:
  - `[Yeni]`: yeşil, yeni yetenek.
  - `[İyileştirme]`: mavi, var olan şeyin daha iyisi.
  - `[Düzeltme]`: turuncu, giderilen hata.
  - `[Önemli]`: kırmızı, kullanıcının dikkat etmesi gereken değişiklik.

  Etiketsiz `###` başlığı düz başlık olarak kalır. Bilinmeyen bir tür de düz metin olarak görünür.
- **Maddeler:** her madde tek bir değişiklik anlatır. Gerekirse maddeyi kalın bir girişle başlatın (`**Ne değişti:**`).
- **Not kutusu:** `>` ile başlayan ardışık satırlar soluk zeminli tek bir kutu olur. Sürümde en fazla bir tane kullanın.
- **Satır içi:** `**kalın**`, `` `kod` `` ve `[metin](https://…)` bağlantıları desteklenir. Bağlantılar tarayıcıda açılır.
- **Dil:** dükkân sahibinin dili. "Eski yol (PSPrinterJob)" gibi iç ayrıntılar yazılmaz. Değişikliği ekranda nerede göreceği yazılır.
