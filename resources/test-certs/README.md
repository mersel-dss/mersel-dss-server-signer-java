# `resources/test-certs/` — Kamu SM test sertifikaları

Bu dizin, Kamu Sertifikasyon Merkezi (Kamu SM) test ortamında **publicly published**
mali mühür test sertifikalarını barındırır. Buradaki PFX'ler:

- Production değildir — Kamu SM tarafından test amaçlı yayımlanmış,
  şifreleri dosya adının son segmentinde **bilerek açıkta** tutulan
  sertifikalardır.
- Mali mühür yetkisi yoktur, gerçek e-Belge gönderiminde kullanılamaz.
- Repo'ya commit edilir çünkü hem CI hem de yerel `verifier-e2e` suite'i
  bunlara bağımlıdır.

> Üretim mali mühür PFX'i bu repo'ya **asla** girmez — production'da
> HSM/PKCS#11 üzerinden referans alınır.

## Naming convention

```
{kurum}_{algo}[_{status}]@{domain}_{password}.pfx
```

- `kurum` — `testkurum17`, `testkurum02`, `testkurum03` (pozitifler) veya
  `testkurum` (negatifler — Kamu SM'in tek bir test cert publish ettiği case'ler)
- `algo` — `ec384` (2026-10 itibarıyla tek set; RSA kaldırıldı)
- `status` (opsiyonel) — `revoked` / `expired` / `suspended`
  (yoksa = `valid`, pozitif default)
- `domain` — Kamu SM ZIP'inde geçen sahiplik adı (`test.gov.tr`, `test.com.tr`)
- `password` — PKCS#12 password (dosya adının son `_` ile başlayan segmenti);
  `PfxTestKey.parsePassword()` regex'i: `^.+_([A-Za-z0-9]+)\.pfx$`

Alias her PFX için sabit: `"1"` (`PfxTestKey.DEFAULT_ALIAS`).

## Pozitif (Status.VALID) — mevcut envanter (✓)

Bu PFX'ler repo'da var ve default `verifier-e2e` matriksinde aktif.
2026-10 itibarıyla tamamı **EC-P384** (RSA seti Kamu SM'de yenilenmediği için
kaldırıldı; EC384 sertifikaları 2028-05'e kadar geçerli):

| Dosya | Algoritma | Sahiplik domain |
|---|---|---|
| `testkurum17_ec384@test.gov.tr_328829.pfx` | EC-P384 | test.gov.tr |
| `testkurum02_ec384@test.com.tr_825095.pfx` | EC-P384 | test.com.tr |
| `testkurum03_ec384@test.com.tr_540425.pfx` | EC-P384 | test.com.tr |

## Mühürleri dışarıdan vermek

Bu sertifikaların süresi dolar ve Kamu SM yenilerini farklı ad ve parolayla
yayımlar. Bu yüzden `/v1/testusercountersign`'ın kullandığı mühürler kodda
tanımlı değildir: hangi mükellefin mührünü verirseniz o kullanılabilir. İki yol
vardır; ikisinde de mükellef dosya adından değil, mührün sertifikasındaki
`SERIALNUMBER`'dan (VKN/TCKN) bulunur.

İmza isteğinde mühür, mükellefin numarasıyla seçilir:

```bash
curl -F document=@imzali.xml -F serialNumber=1234567803 \
     http://localhost:8085/v1/testusercountersign
```

Eski `testCompany` alanı kullanımdan kalkıyor (deprecated); şimdilik çalışır, ama
yalnız üç mükellefi seçebilir. Karşılıkları: `TestKurum17` → `12345678917`,
`TestKurum2` → `1234567802`, `TestKurum3` → `1234567803`.

### Klasörden

Yeni PFX'i `SIGNING_TEST_CERTS_DIRECTORY` dizinine (varsayılan bu dizin) koyun.
Dosya adı serbesttir, yalnız parolayla bitmelidir: `yeni-muhur_540425.pfx`.
Bir mükellefin birden çok mührü varsa en geç biten kullanılır.

### Adresten ya da dosya yolundan

```
SIGNING_TEST_CERTS_SOURCES_0_URL=https://raw.githubusercontent.com/mersel-dss/mersel-dss-server-signer-java/main/resources/test-certs/testkurum02_ec384@test.com.tr_825095.pfx
SIGNING_TEST_CERTS_SOURCES_0_PASSWORD=825095
SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER=1234567802

SIGNING_TEST_CERTS_SOURCES_1_URL=C:\muhurler\yeni-muhur.pfx
SIGNING_TEST_CERTS_SOURCES_1_PASSWORD=540425
```

| Env (`n` 0-19) | Zorunlu | Açıklama |
|---|---|---|
| `SIGNING_TEST_CERTS_SOURCES_{n}_URL` | evet | http(s) adresi ya da dosya yolu; dosya adı serbesttir |
| `SIGNING_TEST_CERTS_SOURCES_{n}_PASSWORD` | dosya adında yoksa | Verilmezse adın sonundaki `_{parola}.pfx` denenir |
| `SIGNING_TEST_CERTS_SOURCES_{n}_SERIALNUMBER` | hayır | Mükellefin VKN/TCKN'si. Verilmezse sertifikadan okunur; verilirse sertifikadakiyle karşılaştırılır |

- Listedeki mühürler dizindekilerin önüne geçer; listede olmayan mükellefler
  dizinden okunur.
- Adresi verilen mühür ilk istekte indirilir, dizinin altındaki `downloaded/`
  klasörüne kaydedilir ve oradan okunur. Adres değişince ya da kayıtlı mührün
  süresi dolunca yeniden indirilir.
- İndirilemeyen mühür için uç 502 `TEST_CERT_DOWNLOAD_FAILED`, parolası ya da
  mükellefi tutmayan için 400 `TEST_CERT_INVALID` döner. `SERIALNUMBER`
  verilmişse dizindeki mühür sessizce kullanılmaz; verilmemişse mührün kimin
  olduğu bilinmediğinden, dizinde geçerli mührü olan mükellefler çalışmaya
  devam eder.
- Hatalı bir girdi servisin açılışını durdurmaz.

### Verilen mühürleri görmek

`GET /v1/testusercountersign/certificates`, adresle ve klasörden verilen bütün
mühürleri döner:

```json
[
  {
    "serialNumber": "1234567803",
    "usable": true,
    "subject": "CN=Test Kurum Üç, SERIALNUMBER=1234567803",
    "issuer": "CN=Mali Mühür Elektronik Sertifika Hizmet Sağlayıcısı - Sürüm 3, ...",
    "validFrom": "2025-05-15T08:20:41Z",
    "validTo": "2028-05-14T08:20:41Z",
    "source": "SIGNING_TEST_CERTS_SOURCES_0_URL",
    "location": "https://ornek.com/testkurum03_***.pfx"
  },
  {
    "serialNumber": "1234567802",
    "usable": false,
    "source": "SIGNING_TEST_CERTS_SOURCES_1_URL",
    "location": "https://ornek.com/yok_***.pfx",
    "errorCode": "TEST_CERT_DOWNLOAD_FAILED",
    "errorMessage": "Test kurum PFX dosyası indirilemedi: ... (HTTP 404)"
  }
]
```

- `serialNumber` mükellefin VKN/TCKN'sidir, sertifikanın seri numarası değildir.
- `usable`, mührün açıldığını ve süresinin dolmadığını söyler. İptal ya da
  askıda olup olmadığına bakılmaz.
- Parolalar ve adresteki sorgu dizesi yanıta yazılmaz.
- Henüz indirilmemiş mühürler bu istekte indirilir.
- `TEST_ENDPOINTS_ENABLED=false` iken bu uç da kapalıdır.

## Negatif (Status.REVOKED / EXPIRED / SUSPENDED) — mevcut envanter (✓)

`CertificateLifecycleNegativeE2ETest` aşağıdaki 3 PFX'i bekler (2026-10
itibarıyla repo'da; RSA negatifleri sertifikaları expire olduğu için
kaldırıldı):

| # | Dosya | Beklenen verifier davranışı |
|---|---|---|
| 1 | `testkurum_revoked_ec384@test.com.tr_670246.pfx` | INDETERMINATE/TOTAL_FAILED, sub=REVOKED |
| 2 | `testkurum_expired_ec384@test.com.tr_041207.pfx` | INDETERMINATE/TOTAL_FAILED, sub=OUT_OF_BOUNDS_NOT_FRESH / EXPIRED |
| 3 | `testkurum_suspended_ec384@test.com.tr_242195.pfx` | INDETERMINATE, sub=CERTIFICATE_HOLD |

### Adım adım indirme (negatif PFX yenilenmesi gerekirse)

1. https://kamusm.bilgem.tubitak.gov.tr/hizmetler/test_sistemi/test_sistemi_kullanici_sertifikalari.jsp
   → "Mali Mühür Sertifikaları" bölümü.
2. İptal / süresi geçmiş / askıda kategorilerindeki ZIP'leri ayrı ayrı indir.
   Her ZIP için Kamu SM email onayı + captcha isteyebilir; otomasyona uygun
   değildir.
3. ZIP'i aç → içinde 1 adet `.pfx` ve 1 adet `pass.txt` (veya benzer)
   vardır. `pass.txt`'deki PKCS#12 şifresini hatırla.
4. PFX'i `resources/test-certs/` altına aşağıdaki adla **rename ederek**
   kopyala:

   ```
   testkurum_revoked_ec384@test.com.tr_{PASS.TXT İÇERİĞİ}.pfx
   ```

   Örnek: pass.txt → `847291` ise dosya adı
   `testkurum_revoked_ec384@test.com.tr_847291.pfx` olur.

5. PFX dosyalarının repo'da görüldüğünü doğrula:

   ```bash
   ls -la resources/test-certs/testkurum_*.pfx
   ```

### Şifrenin dosya adında olmasının nedeni

`PfxTestKey` enum constructor'ı dosya adının son `_` segmentinden PKCS#12
şifresini parse eder (yani enum'a şifre **yazmaz**). Bu yaklaşım:

- Yeni PFX eklemek için kod değişikliği gerektirmez (sadece enum'a yeni
  constant eklenir, dosya adından şifre okunur).
- Test sertifikaları zaten public olduğu için "güvenlik" gerekçesi yok.
- Production yolunda **kullanılmaz**: production'da PIN HSM'de saklanır,
  PFX/şifre kombinasyonu yoktur.

## Testleri çalıştırma

PFX'leri yerleştirdikten sonra:

```bash
# Sadece lifecycle negatif testleri (verifier-e2e tag'i)
mvn test \
    -Dtest=CertificateLifecycleNegativeE2ETest \
    -Dgroups=verifier-e2e \
    -DexcludedGroups=

# Tüm verifier-e2e suite (pozitif + negatif)
mvn test -Dgroups=verifier-e2e -DexcludedGroups=
```

Dosya yoksa testler `Assumptions.assumeTrue(...)` ile graceful skip eder —
suite kırılmaz, sadece "skipped" raporlanır.

## Klasör hijyeni

- `*.pfx` dosyaları repo'ya commit edilir (yukarıda açıklandığı üzere — test material).
- ZIP, `pass.txt` veya başka indirilmiş artefakt **bu dizine konmaz**;
  sadece rename edilmiş `.pfx` dosyası kalır.
- Bu README'yi güncel tut: yeni Kamu SM test sertifikası kategorisi
  eklendiğinde önce bu tabloya satır ekle, sonra `PfxTestKey` enum'una.
