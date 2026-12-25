package io.mersel.dss.signer.api.services.signature.xades;

import com.sun.net.httpserver.HttpServer;
import io.mersel.dss.signer.api.exceptions.SignatureException;
import io.mersel.dss.signer.api.models.enums.TestCompany;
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
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCompanyKeyLoaderTest {

    private static final Path CERTS = Paths.get("resources/test-certs");
    private static final String KURUM_3 = TestCompany.TestKurum3.getPfxFileName();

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
        TestCompanyKeyLoader loader = loader(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "540425");

        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));
    }

    @Test
    @DisplayName("İndirilen mühür diske kaydedilir; servis yeniden başlayınca da oradan okunur, adres değişince indirilir")
    void readsDownloadedFileFromDisk() {
        loader("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3).load(TestCompany.TestKurum3);
        status = 500;

        TestCompanyKeyLoader restarted = loader("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3);
        assertOwner("1234567803", restarted.load(TestCompany.TestKurum3));
        assertEquals(1, requests.get());

        assertCode("TEST_CERT_DOWNLOAD_FAILED",
                loader("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "yeni/" + KURUM_3), TestCompany.TestKurum3);
    }

    @Test
    @DisplayName("Kaydedilen mührün süresi dolunca aynı adresten yenisi indirilir")
    void downloadsAgainWhenSavedFileExpires() throws Exception {
        served = pfx("1234567803", "540425", -1);
        TestCompanyKeyLoader loader = loader("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3);
        assertTrue(expiry(loader.load(TestCompany.TestKurum3)).before(new Date()));

        served = Files.readAllBytes(CERTS.resolve(KURUM_3));
        assertTrue(expiry(loader.load(TestCompany.TestKurum3)).after(new Date()));
        loader.load(TestCompany.TestKurum3);
        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("Diske kaydedilemese de indirilen mühür kullanılır")
    void worksWithoutWritableDirectory() throws Exception {
        Path file = Files.createFile(directory.resolve("dizin-degil"));
        TestCompanyKeyLoader loader = new TestCompanyKeyLoader(file.toString(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3));

        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));
    }

    @Test
    @DisplayName("Klasörde adı farklı mühür de bulunur; süresi dolmuş bilinen mührün yerine geçerli olanı seçilir")
    void readsRenewedFileFromDirectory() throws Exception {
        Files.copy(CERTS.resolve(KURUM_3), directory.resolve("yeni_540425.pfx"));
        assertOwner("1234567803", loader().load(TestCompany.TestKurum3));

        Files.write(directory.resolve(KURUM_3), pfx("1234567803", TestCompany.TestKurum3.getPfxPassword(), -1));
        assertTrue(expiry(loader().load(TestCompany.TestKurum3)).after(new Date()));

        Files.write(directory.resolve("daha-yeni_parola.PFX"), pfx("1234567803", "parola", 5000));
        assertTrue(expiry(loader().load(TestCompany.TestKurum3)).after(new Date(
                System.currentTimeMillis() + TimeUnit.DAYS.toMillis(4000))));
        assertEquals(0, requests.get());
    }

    @Test
    @DisplayName("Klasördeki mührün parolası adında yoksa hata iletisi dosyayı söyler")
    void namesUnreadableFilesInDirectory() throws Exception {
        Files.copy(CERTS.resolve(KURUM_3), directory.resolve("muhur.pfx"));

        SignatureException e = assertCode("TEST_CERT_NOT_FOUND", loader(), TestCompany.TestKurum3);
        assertTrue(e.getMessage().contains("muhur.pfx"), e.getMessage());
    }

    @Test
    @DisplayName("Parola verilmezse dosya adından denenir, addaki kurum numarasına bakılmaz")
    void ignoresCompanyInFileName() throws Exception {
        TestCompanyKeyLoader loader = new TestCompanyKeyLoader(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "test02%40a_540425.pfx?imza=a_1"));

        assertOwner("1234567802", loader.load(TestCompany.TestKurum2));
        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));
        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("Serial number verilirse mühür yalnız o mükellef istenince indirilir; tutmuyorsa kullanılmaz")
    void checksConfiguredSerialNumber() throws Exception {
        TestCompanyKeyLoader loader = new TestCompanyKeyLoader(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "540425",
                "SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER", "12345678917"));

        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));
        assertEquals(0, requests.get());

        SignatureException e = assertCode("TEST_CERT_INVALID", loader, TestCompany.TestKurum17);
        assertTrue(e.getMessage().contains("1234567803"), e.getMessage());
    }

    @Test
    @DisplayName("Parola hiçbir yerde yoksa ya da yanlışsa hangi env'in eksik olduğu söylenir")
    void explainsMissingAndWrongPassword() {
        SignatureException missing = assertCode("TEST_CERT_INVALID",
                loader("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx"), TestCompany.TestKurum3);
        assertTrue(missing.getMessage().contains("SIGNING_TEST_CERTS_SOURCES_0_PASSWORD"), missing.getMessage());

        assertCode("TEST_CERT_INVALID", loader(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + "muhur.pfx",
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "yanlis"), TestCompany.TestKurum3);
    }

    @Test
    @DisplayName("Dosya yolu verilen mühür, dizindekinin önüne geçer")
    void readsConfiguredFile() throws Exception {
        Path renewed = directory.resolve("yeni.pfx");
        TestCompanyKeyLoader loader = new TestCompanyKeyLoader(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", renewed.toString(),
                "SIGNING_TEST_CERTS_SOURCES_0_PASSWORD", "540425",
                "SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER", "1234567803"));
        assertCode("TEST_CERT_NOT_FOUND", loader, TestCompany.TestKurum3);

        Files.copy(CERTS.resolve(KURUM_3), renewed);
        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));
    }

    @Test
    @DisplayName("Mükellefi belli mühür indirilemezse sessizce dizindeki kullanılmaz; sonraki istek yeniden dener")
    void doesNotFallBackWhenDownloadFails() throws Exception {
        TestCompanyKeyLoader loader = new TestCompanyKeyLoader(repositoryCerts(), environment(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3 + "?anahtar=gizli",
                "SIGNING_TEST_CERTS_SOURCES_0_SERIALNUMBER", "1234567803"));
        status = 404;

        SignatureException e = assertCode("TEST_CERT_DOWNLOAD_FAILED", loader, TestCompany.TestKurum3);
        assertTrue(e.getMessage().contains("HTTP 404"), e.getMessage());
        assertFalse(e.getMessage().contains("gizli"), e.getMessage());

        status = 200;
        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));
    }

    @Test
    @DisplayName("Kimin olduğu bilinmeyen mühür indirilemezse, dizinde geçerli mührü olan kurumlar çalışmaya devam eder")
    void unknownBrokenSourceDoesNotBlockDirectory() throws Exception {
        status = 404;
        TestCompanyKeyLoader loader = loader("SIGNING_TEST_CERTS_SOURCES_0_URL", baseUrl + KURUM_3);

        String known = TestCompany.TestKurum2.getPfxFileName();
        Files.copy(CERTS.resolve(known), directory.resolve(known));
        assertOwner("1234567802", loader.load(TestCompany.TestKurum2));
        assertCode("TEST_CERT_DOWNLOAD_FAILED", loader, TestCompany.TestKurum3);

        Files.write(directory.resolve(KURUM_3), pfx("1234567803", TestCompany.TestKurum3.getPfxPassword(), -1));
        assertCode("TEST_CERT_DOWNLOAD_FAILED", loader, TestCompany.TestKurum3);
    }

    @Test
    @DisplayName("Hatalı bir girdi açılışı durdurmaz, diğer mühürleri engellemez; sıra atlanabilir")
    void invalidEntryDoesNotBlockOthers() {
        TestCompanyKeyLoader loader = loader(
                "SIGNING_TEST_CERTS_SOURCES_0_URL", "https://ornek com/x_1.pfx?anahtar=gizli",
                "SIGNING_TEST_CERTS_SOURCES_3_URL", baseUrl + KURUM_3);

        assertOwner("1234567803", loader.load(TestCompany.TestKurum3));

        SignatureException e = assertCode("TEST_CERT_INVALID", loader, TestCompany.TestKurum2);
        assertFalse(e.getMessage().contains("gizli"), e.getMessage());
    }

    @Test
    @DisplayName("Ayar yoksa dizindeki dosya okunur; o da yoksa TEST_CERT_NOT_FOUND")
    void readsDirectoryByDefault() {
        for (TestCompany testCompany : TestCompany.values()) {
            assertOwner(testCompany.getSerialNumber(),
                    new TestCompanyKeyLoader(CERTS.toString(), environment()).load(testCompany));
        }

        assertCode("TEST_CERT_NOT_FOUND", loader(), TestCompany.TestKurum3);
    }

    /** Depodaki üç mührün kopyası; indirilenler depoya yazılmasın. */
    private String repositoryCerts() throws IOException {
        for (TestCompany testCompany : TestCompany.values()) {
            Files.copy(CERTS.resolve(testCompany.getPfxFileName()), directory.resolve(testCompany.getPfxFileName()),
                    StandardCopyOption.REPLACE_EXISTING);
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
    private TestCompanyKeyLoader loader(String... variables) {
        return new TestCompanyKeyLoader(directory.toString(), environment(variables));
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

    private static SignatureException assertCode(String code, TestCompanyKeyLoader loader, TestCompany testCompany) {
        SignatureException e = assertThrows(SignatureException.class, () -> loader.load(testCompany));
        assertEquals(code, e.getErrorCode());
        return e;
    }

    private static void assertOwner(String partyIdentification, KeyStore.PrivateKeyEntry entry) {
        String subject = ((X509Certificate) entry.getCertificate()).getSubjectX500Principal().toString();
        assertTrue(subject.contains("SERIALNUMBER=" + partyIdentification), subject);
    }
}
