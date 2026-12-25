package io.mersel.dss.signer.api.services.signature.xades;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.mersel.dss.signer.api.exceptions.SignatureException;
import io.mersel.dss.signer.api.dtos.TestCertificateDto;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import javax.security.auth.x500.X500Principal;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCertificateStoreTest {

    private static final Path CERTS = Paths.get("resources/test-certs");
    private static final String KURUM_2 = "testkurum02_ec384@test.com.tr_825095.pfx";
    private static final String KURUM_17 = "testkurum17_ec384@test.gov.tr_328829.pfx";
    private static final String KURUM_3 = "testkurum03_ec384@test.com.tr_540425.pfx";

    @TempDir
    Path directory;

    private HttpServer server;
    private String baseUrl;
    private volatile int status = 200;
    private volatile byte[] served;
    private final AtomicInteger requests = new AtomicInteger();

    @BeforeEach
    void startServer() throws Exception {
        served = Files.readAllBytes(CERTS.resolve(KURUM_3));
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            byte[] body = status == 200 ? served : new byte[]{'x'};
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/muhurler/";
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    @DisplayName("Dosya adında mükellef ve parola yoksa: parola env'den, mükellef mührün içinden okunur")
    void readsOwnerFromCertificate() {
        TestCertificateStore store = store(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "540425");

        assertOwner("1234567803", store.load("1234567803"));
    }

    @Test
    @DisplayName("İndirilen mühür diske kaydedilir; servis yeniden başlayınca da oradan okunur, adres değişince indirilir")
    void readsDownloadedFileFromDisk() {
        store("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3).load("1234567803");
        status = 500;

        TestCertificateStore restarted = store("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3);
        assertOwner("1234567803", restarted.load("1234567803"));
        assertEquals(1, requests.get());

        assertCode("TEST_CERT_DOWNLOAD_FAILED",
                store("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "yeni/" + KURUM_3), "1234567803");
    }

    @Test
    @DisplayName("Kaydedilen mührün süresi dolunca aynı adresten yenisi indirilir")
    void downloadsAgainWhenSavedFileExpires() throws Exception {
        served = pfx("1234567803", "540425", -1);
        TestCertificateStore store = store("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3);
        assertTrue(expiry(store.load("1234567803")).before(new Date()));

        served = Files.readAllBytes(CERTS.resolve(KURUM_3));
        assertTrue(expiry(store.load("1234567803")).after(new Date()));
        store.load("1234567803");
        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("Diske kaydedilemese de indirilen mühür kullanılır")
    void worksWithoutWritableDirectory() throws Exception {
        Path file = Files.createFile(directory.resolve("dizin-degil"));
        TestCertificateStore store = new TestCertificateStore(file.toString(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3));

        assertOwner("1234567803", store.load("1234567803"));
    }

    @Test
    @DisplayName("Klasörde adı farklı mühür de bulunur; aynı mükellefin en geç biten mührü seçilir")
    void readsRenewedFileFromDirectory() throws Exception {
        Files.copy(CERTS.resolve(KURUM_3), directory.resolve("yeni_540425.pfx"));
        assertOwner("1234567803", store().load("1234567803"));

        Files.write(directory.resolve(KURUM_3), pfx("1234567803", "540425", -1));
        assertTrue(expiry(store().load("1234567803")).after(new Date()));

        Files.write(directory.resolve("daha-yeni_parola.PFX"), pfx("1234567803", "parola", 5000));
        assertTrue(expiry(store().load("1234567803")).after(new Date(
                System.currentTimeMillis() + TimeUnit.DAYS.toMillis(4000))));
        assertEquals(0, requests.get());
    }

    @Test
    @DisplayName("Klasördeki mührün parolası adında yoksa hata iletisi dosyayı söyler")
    void namesUnreadableFilesInDirectory() throws Exception {
        Files.copy(CERTS.resolve(KURUM_3), directory.resolve("muhur.pfx"));

        SignatureException e = assertCode("TEST_CERT_NOT_FOUND", store(), "1234567803");
        assertTrue(e.getMessage().contains("muhur.pfx"), e.getMessage());
    }

    @Test
    @DisplayName("Parola verilmezse dosya adından denenir, addaki kurum numarasına bakılmaz")
    void ignoresCompanyInFileName() throws Exception {
        TestCertificateStore store = new TestCertificateStore(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "test02%40a_540425.pfx?imza=a_1"));

        assertOwner("1234567802", store.load("1234567802"));
        assertOwner("1234567803", store.load("1234567803"));
        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("Serial number verilirse mühür yalnız o mükellef istenince indirilir; tutmuyorsa kullanılmaz")
    void checksConfiguredSerialNumber() throws Exception {
        TestCertificateStore store = new TestCertificateStore(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "540425",
                "SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER", "12345678917"));

        assertOwner("1234567803", store.load("1234567803"));
        assertEquals(0, requests.get());

        SignatureException e = assertCode("TEST_CERT_INVALID", store, "12345678917");
        assertTrue(e.getMessage().contains("1234567803"), e.getMessage());
    }

    @Test
    @DisplayName("Parola hiçbir yerde yoksa ya da yanlışsa hangi env'in eksik olduğu söylenir")
    void explainsMissingAndWrongPassword() {
        SignatureException missing = assertCode("TEST_CERT_INVALID",
                store("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx"), "1234567803");
        assertTrue(missing.getMessage().contains("SIGNING_TEST_CERTS_SOURCES_0_PASSWORD"), missing.getMessage());

        assertCode("TEST_CERT_INVALID", store(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "yanlis"), "1234567803");
    }

    @Test
    @DisplayName("Dosya yolu verilen mühür, dizindekinin önüne geçer")
    void readsConfiguredFile() throws Exception {
        Path renewed = directory.resolve("yeni.pfx");
        TestCertificateStore store = new TestCertificateStore(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", renewed.toString(),
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "540425",
                "SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER", "1234567803"));
        assertCode("TEST_CERT_NOT_FOUND", store, "1234567803");

        Files.copy(CERTS.resolve(KURUM_3), renewed);
        assertOwner("1234567803", store.load("1234567803"));
    }

    @Test
    @DisplayName("Mükellefi belli mühür indirilemezse sessizce dizindeki kullanılmaz; sonraki istek yeniden dener")
    void doesNotFallBackWhenDownloadFails() throws Exception {
        TestCertificateStore store = new TestCertificateStore(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3 + "?anahtar=gizli",
                "SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER", "1234567803"));
        status = 404;

        SignatureException e = assertCode("TEST_CERT_DOWNLOAD_FAILED", store, "1234567803");
        assertTrue(e.getMessage().contains("HTTP 404"), e.getMessage());
        assertFalse(e.getMessage().contains("gizli"), e.getMessage());

        status = 200;
        assertOwner("1234567803", store.load("1234567803"));
    }

    @Test
    @DisplayName("Kimin olduğu bilinmeyen mühür indirilemezse, dizinde geçerli mührü olan kurumlar çalışmaya devam eder")
    void unknownBrokenSourceDoesNotBlockDirectory() throws Exception {
        status = 404;
        TestCertificateStore store = store("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3);

        Files.copy(CERTS.resolve(KURUM_2), directory.resolve(KURUM_2));
        assertOwner("1234567802", store.load("1234567802"));
        assertCode("TEST_CERT_DOWNLOAD_FAILED", store, "1234567803");

        Files.write(directory.resolve(KURUM_3), pfx("1234567803", "540425", -1));
        assertCode("TEST_CERT_DOWNLOAD_FAILED", store, "1234567803");
    }

    @Test
    @DisplayName("Hatalı bir girdi açılışı durdurmaz, diğer mühürleri engellemez; sıra atlanabilir")
    void invalidEntryDoesNotBlockOthers() {
        TestCertificateStore store = store(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", "https://ornek com/x_1.pfx?anahtar=gizli",
                "SIGNING_TEST_CERTS_SOURCES_3_URL", baseUrl + KURUM_3);

        assertOwner("1234567803", store.load("1234567803"));

        SignatureException e = assertCode("TEST_CERT_INVALID", store, "1234567802");
        assertFalse(e.getMessage().contains("gizli"), e.getMessage());
    }

    @Test
    @DisplayName("Ayar yoksa dizindeki dosya okunur; o da yoksa TEST_CERT_NOT_FOUND")
    void readsDirectoryByDefault() {
        for (String serialNumber : new String[]{"1234567802", "1234567803", "12345678917"}) {
            assertOwner(serialNumber, new TestCertificateStore(CERTS.toString(), environment()).load(serialNumber));
        }

        assertCode("TEST_CERT_NOT_FOUND", store(), "1234567803");
    }

    @Test
    @DisplayName("Hangi mükellefin mührü verilirse o kullanılabilir: env'den ya da klasörden")
    void acceptsAnyTaxpayer() throws Exception {
        served = pfx("1234561232", "parola", 100);
        Files.write(directory.resolve("baska_parola.pfx"), pfx("9876543210", "parola", 100));
        TestCertificateStore store = store(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "parola");

        assertOwner("1234561232", store.load("1234561232"));
        assertOwner("9876543210", store.load("9876543210"));
        assertCode("TEST_CERT_NOT_FOUND", store, "1111111111");
    }

    @Test
    @DisplayName("Verilen bütün mühürler listelenir: mükellef, bitiş tarihi, açılamayanların nedeni; parola yazılmaz")
    void listsCertificates() throws Exception {
        Files.write(directory.resolve("a_gizli1.pfx"), pfx("1234561232", "gizli1", -1));
        Files.write(directory.resolve("b_gizli2.pfx"), pfx("1234561232", "baska", 100));
        Files.write(directory.resolve("c.pfx"), pfx("1234561232", "baska", 100));
        TestCertificateStore store = store(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3 + "?anahtar=gizli3",
                "SIGNING_TEST_CERTS_SOURCES_4_URL", directory.resolve("yok_gizli4.pfx").toString(),
                "SIGNING_TEST_CERTS_SOURCES_4_SERIALNUMBER", "1234567802");

        List<TestCertificateDto> certificates = store.list();

        assertEquals(5, certificates.size());
        TestCertificateDto fromUrl = certificates.get(0);
        assertEquals("1234567803", fromUrl.getSerialNumber());
        assertTrue(fromUrl.isUsable());
        assertTrue(fromUrl.getValidTo().after(new Date()));
        assertEquals("SIGNING_TEST_CERTS_SOURCES_0_URL", fromUrl.getSource());

        TestCertificateDto missing = certificates.get(1);
        assertEquals("1234567802", missing.getSerialNumber());
        assertEquals("SIGNING_TEST_CERTS_SOURCES_4_URL", missing.getSource());
        assertEquals("TEST_CERT_NOT_FOUND", missing.getErrorCode());

        TestCertificateDto expired = certificates.get(2);
        assertEquals("1234561232", expired.getSerialNumber());
        assertFalse(expired.isUsable());
        assertNull(expired.getErrorCode());
        assertTrue(expired.getValidTo().before(new Date()));

        assertEquals("TEST_CERT_INVALID", certificates.get(3).getErrorCode());
        assertEquals("TEST_CERT_INVALID", certificates.get(4).getErrorCode());
        assertEquals("c.pfx", certificates.get(4).getLocation());

        String json = new ObjectMapper().writeValueAsString(certificates);
        assertFalse(json.contains("gizli"), json);
        assertFalse(json.contains("540425"), json);
    }

    /** Depodaki üç mührün kopyası; indirilenler depoya yazılmasın. */
    private String repositoryCerts() throws IOException {
        for (String file : new String[]{KURUM_2, KURUM_3, KURUM_17}) {
            Files.copy(CERTS.resolve(file), directory.resolve(file), StandardCopyOption.REPLACE_EXISTING);
        }
        return directory.toString();
    }

    /** Verilen mükellefe, bugünden itibaren {@code days} gün geçerli (eksi: dolmuş) bir mühür. */
    private static byte[] pfx(String serialNumber, String password, int days) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        X500Principal subject = new X500Principal("CN=Test, SERIALNUMBER=" + serialNumber);
        long now = System.currentTimeMillis();
        X509Certificate certificate = new JcaX509CertificateConverter().getCertificate(
                new JcaX509v3CertificateBuilder(subject, BigInteger.ONE,
                        new Date(now - TimeUnit.DAYS.toMillis(30)), new Date(now + TimeUnit.DAYS.toMillis(days)),
                        subject, keys.getPublic())
                        .build(new JcaContentSignerBuilder("SHA256withRSA").build(keys.getPrivate())));

        KeyStore keyStore = KeyStore.getInstance("PKCS12", new BouncyCastleProvider());
        keyStore.load(null, null);
        keyStore.setKeyEntry("1", keys.getPrivate(), password.toCharArray(), new Certificate[]{certificate});
        ByteArrayOutputStream pfx = new ByteArrayOutputStream();
        keyStore.store(pfx, password.toCharArray());
        return pfx.toByteArray();
    }

    private static Date expiry(KeyStore.PrivateKeyEntry entry) {
        return ((X509Certificate) entry.getCertificate()).getNotAfter();
    }

    /** Mühür dizini boş olan bir kurulum. */
    private TestCertificateStore store(String... variables) {
        return new TestCertificateStore(directory.toString(), environment(variables));
    }

    /** Spring Boot'un açılışta kurduğu gibi, env adlarını ayar adlarına çeviren ortam. */
    private static Environment environment(String... variables) {
        Map<String, Object> values = new HashMap<>();
        for (int i = 0; i < variables.length; i += 2) {
            values.put(variables[i], variables[i + 1]);
        }
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, values));
        ConfigurationPropertySources.attach(environment);
        return environment;
    }

    private static SignatureException assertCode(String code, TestCertificateStore store, String serialNumber) {
        SignatureException e = assertThrows(SignatureException.class, () -> store.load(serialNumber));
        assertEquals(code, e.getErrorCode());
        return e;
    }

    private static void assertOwner(String partyIdentification, KeyStore.PrivateKeyEntry entry) {
        String subject = ((X509Certificate) entry.getCertificate()).getSubjectX500Principal().toString();
        assertTrue(subject.contains("SERIALNUMBER=" + partyIdentification), subject);
    }
}
