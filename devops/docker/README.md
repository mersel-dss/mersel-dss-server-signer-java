# Docker Deployment

Mersel DSS Signer API'nin container imajı ve compose stack'i.

## İçerik

```
devops/docker/
├── Dockerfile                       # Production multi-stage (maven build → JRE 8 runtime)
├── Dockerfile.pkcs11-tests          # Integration test image (softhsm2 + opensc + JDK)
├── docker-compose.yml               # sign-api + prometheus + grafana (+ alertmanager profile)
├── .dockerignore
├── .env.example                     # Production env şablonu
├── .env.test.kurum17                # Test Kurum 17 (EC-384, PIN 328829)
├── .env.test.kurum2                 # Test Kurum 2 (EC-384, PIN 825095)
├── .env.test.kurum3                 # Test Kurum 3 (EC-384, PIN 540425)
├── .env -> .env.test.kurum17        # Symlink → default development env
├── unix/start-test-kurum.sh         # Parametreli helper (./start-test-kurum.sh 2 ec384)
├── windows/start-test-kurum.ps1     # PowerShell muadili
└── README.md
```

> **Not**: Mevcut dosya tek parametreli helper script'tir (kurum_no + cert_type). Eski README'deki `start-test-kurum1.sh`, `start-test-kurum2.sh` gibi ayrı dosyalar konsolide edildi.

---

## Hızlı Başlangıç

### En hızlı yol — varsayılan test sertifikası

```bash
cd devops/docker
docker-compose up -d
```

Varsayılan olarak `.env -> .env.test.kurum17` symlink'i devreye girer (EC-384 test PFX, network kapalı).

### Parametreli helper ile farklı kurum / algoritma

```bash
# Unix/Linux/macOS
./unix/start-test-kurum.sh 17                 # Kurum 17 EC-P384 (default)
./unix/start-test-kurum.sh 2                  # Kurum 2 EC-P384
./unix/start-test-kurum.sh 3                  # Kurum 3 EC-P384

# Windows (PowerShell)
.\windows\start-test-kurum.ps1 17
.\windows\start-test-kurum.ps1 2
.\windows\start-test-kurum.ps1 3
```

Script `.env.temp` üretir ve `docker-compose --env-file .env.temp up -d` çağırır. Compose'un kendi env dosyasını kirletmez.

### Production

```bash
# .env.example'dan kendi env dosyanı oluştur
cp .env.example .env.production
nano .env.production  # PFX_PATH, CERTIFICATE_PIN, TS_USER_*, vb.

# Production env ile başlat
docker-compose --env-file .env.production up -d
```

PFX dosyasını volumed olarak içeri al:

```yaml
# docker-compose.yml içinde
volumes:
  - /etc/mersel-dss-signer/certs:/app/certs:ro
```

> **Production önerisi**: Bare-metal Linux'ta SystemD ile çalışmak smart card / AKİS HSM senaryolarında daha az operasyonel acı verir. Bkz. [`devops/systemd/`](../systemd/).

---

## Endpoint'ler

| Servis | URL | Default kimlik |
|---|---|---|
| Sign API | http://localhost:8085 | — |
| Health  | http://localhost:8085/actuator/health | — |
| Prometheus metrics | http://localhost:8085/actuator/prometheus | — |
| OpenAPI JSON | http://localhost:8085/api-docs | — |
| Prometheus UI | http://localhost:9090 | — |
| Grafana | http://localhost:3000 | `admin` / `admin` |
| AlertManager | http://localhost:9093 (`--profile monitoring-full`) | — |

---

## Test Sertifikaları (repo içi)

| Kurum | Algoritma | PFX | PIN |
|---|---|---|---|
| Kurum 17 | EC-P384 | `testkurum17_ec384@test.gov.tr_328829.pfx` | `328829` |
| Kurum 2 | EC-P384 | `testkurum02_ec384@test.com.tr_825095.pfx` | `825095` |
| Kurum 3 | EC-P384 | `testkurum03_ec384@test.com.tr_540425.pfx` | `540425` |

> 2026-10: RSA-2048 test sertifikaları Kamu SM tarafından yenilenmediği için
> kaldırıldı (geçerlilikleri doldu). EC-P384 seti 2028-05'e kadar geçerli.

Üçünün de alias'ı `1`'dir (`CERTIFICATE_ALIAS=1`).

Yerleşim: `resources/test-certs/` — Dockerfile build-time'da `/app/test-certs/` altına kopyalar (development image için). Production'da kendi PFX'inizi bind-mount edersiniz.

`/v1/testusercountersign` de test PFX'lerini bu dizinden okur (`SIGNING_TEST_CERTS_DIRECTORY`, imajda ve compose'da varsayılan `/app/test-certs`).

---

## Compose Profile'ları

```bash
# Default: sign-api + prometheus + grafana
docker-compose up -d

# AlertManager dahil
docker-compose --profile monitoring-full up -d

# Sadece sign-api (prometheus/grafana olmadan)
docker-compose up -d sign-api
```

---

## Operasyon Komutları

```bash
# Loglar
docker-compose logs -f sign-api

# Status
docker-compose ps

# Restart
docker-compose restart sign-api

# Tek servisin env'ini gör
docker-compose exec sign-api env | grep -E "(PFX|PKCS11|TS_)"

# Container'ın içine gir
docker-compose exec sign-api sh

# Container'da Java thread dump (deadlock şüphesi için)
docker-compose exec sign-api sh -c 'kill -3 1; sleep 1; cat /proc/1/fd/1' | head -200

# Cleanup
docker-compose down            # container + network
docker-compose down -v         # YUKARI + volume'ler (Prometheus retention dahil)
docker-compose down --rmi all  # YUKARI + image'ler
```

---

## Image Build

```bash
# Standart build
docker-compose build sign-api

# No-cache (dependency güncellemesi sonrası)
docker-compose build --no-cache sign-api

# Multi-arch (CI gibi)
docker buildx build \
    --platform linux/amd64,linux/arm64 \
    -t mersel/dss-signer-api:0.4.0 \
    -f devops/docker/Dockerfile \
    ../..
```

`Dockerfile` iki-aşamalı: `maven:3.8-openjdk-8` ile build, `eclipse-temurin:8-jre` ile runtime. Runtime image yaklaşık 250 MB, fat-jar 60-80 MB.

---

## Production Hardening Önerileri

```yaml
# docker-compose.yml içinde sign-api servisine ekle
services:
  sign-api:
    read_only: true
    tmpfs:
      - /tmp
      - /app/logs:size=512m
    cap_drop: [ALL]
    cap_add:
      - NET_BIND_SERVICE  # 8085 < 1024 değilse gereksiz
    security_opt:
      - no-new-privileges:true
    deploy:
      resources:
        limits:
          cpus: '2'
          memory: 2G
        reservations:
          memory: 512M
```

> AKİS HSM senaryosunda `read_only: true` ile PC/SC socket'i uyumlu çalışabilir; ama smart card için zaten bind-mount + `privileged: true` gerektiğinden container yaklaşımı önerilmez.

---

## Sorun Giderme

```bash
# Container kalkmıyor — exit code'a bak
docker-compose ps -a
docker-compose logs sign-api | tail -100

# "exec format error" — multi-arch mismatch
docker inspect sign-api --format '{{.Config.Image}} {{.Image}}'
# arm64 host'ta amd64 image: docker pull --platform linux/arm64/v8 ...

# Spring Boot kalkmadı — health check 60sn start_period bekler
docker-compose logs sign-api 2>&1 | grep -i "started\|error"

# Network sorunu — sign-api ↔ prometheus
docker-compose exec prometheus wget -qO- http://sign-api:8085/actuator/prometheus | head

# Volume yetki sorunu (özellikle Linux host'ta)
docker-compose exec sign-api ls -la /app/certs /app/logs
# UID 1000 (signapi) yazabiliyor mu?
```

---

## İlgili Dokümanlar

- [`devops/README.md`](../README.md) — Genel deployment matrisi
- [`devops/systemd/`](../systemd/) — Linux native servis (smart card için tercih)
- [`devops/windows-service/`](../windows-service/) — Windows native servis
- [`devops/monitoring/`](../monitoring/) — Prometheus/Grafana detayları
- [`docs/RUN_PROFILES.md`](../../docs/RUN_PROFILES.md) — Spring profile mimarisi
- [Docker Deployment Guide](https://dss.mersel.dev/devops/docker) — Online doc
