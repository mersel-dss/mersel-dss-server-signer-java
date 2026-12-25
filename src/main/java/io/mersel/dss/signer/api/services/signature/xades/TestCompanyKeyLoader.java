package io.mersel.dss.signer.api.services.signature.xades;

import io.mersel.dss.signer.api.exceptions.SignatureException;
import io.mersel.dss.signer.api.models.enums.TestCompany;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;
import org.springframework.util.StringUtils;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.x500.X500Principal;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code /v1/testusercountersign} için Kamu SM test mühürlerinin (PFX)
 * anahtarını yükler. Kamu SM bu mühürleri süreleri doldukça yeni ad ve
 * parolayla yayımlar; bu yüzden uygulamaya dışarıdan verilebilirler. Her test
 * kurumu için sırayla:
 *
 * <ol>
 *   <li><b>{@code signing.test-certs.sources[n]}</b> — mührün http(s) adresi
 *       ya da dosya yolu ({@code url}), parolası ({@code password}) ve
 *       mükellefin VKN/TCKN'si ({@code serialnumber}). Env karşılığı
 *       {@code SIGNING_TEST_CERTS_SOURCES_0_URL}, {@code ..._0_PASSWORD},
 *       {@code ..._0_SERIALNUMBER}. Yalnız {@code url} zorunludur.</li>
 *   <li><b>{@code signing.test-certs.directory}</b> dizini: önce adı
 *       {@link TestCompany}'de yazan dosya; o yoksa ya da süresi dolduysa
 *       dizindeki, bu mükellefe ait en geç biten mühür.</li>
 * </ol>
 *
 * <p>Mükellef dosya adından değil, mührün sertifikasından okunur. Parola
 * verilmediyse dosya adının sonundaki {@code _parola.pfx} denenir.</p>
 *
 * <p>Adresi verilen mühür bir kez indirilir, dizinin altındaki
 * {@code downloaded/} klasörüne kaydedilir ve oradan okunur; adres değişince
 * ya da kayıtlı mührün süresi dolunca yeniden indirilir. {@code serialnumber}
 * verilmiş bir mühür açılamazsa dizindekine <em>geçilmez</em>: bilerek
 * verilen mühür yerine sessizce başkasıyla imza atılmasın.</p>
 *
 * <p>Mühürler istek geldikçe okunur; hatalı bir girdi uygulamanın açılışını
 * durdurmaz, çünkü aynı uygulama üretim imzasını da atar.</p>
 */
@Component
public class TestCompanyKeyLoader {

    private static final Logger LOGGER = LoggerFactory.getLogger(TestCompanyKeyLoader.class);

    private static final String DEFAULT_DIRECTORY = "resources/test-certs";
    private static final String DOWNLOAD_DIRECTORY = "downloaded";
    private static final int MAX_SOURCES = 20;
    /** Kamu SM test PFX'lerinin hepsinde alias budur. */
    private static final String DEFAULT_ALIAS = "1";
    private static final String SERIAL_NUMBER_OID = "2.5.4.5";

    private static final Pattern PASSWORD_IN_FILE_NAME = Pattern.compile(
            "_([^_/\\\\]+)\\.(?:pfx|p12)$", Pattern.CASE_INSENSITIVE);

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    /** Test PFX'leri birkaç KB'dir; yanlış bir adres belleği doldurmasın. */
    private static final int MAX_DOWNLOAD_BYTES = 1024 * 1024;

    private final Path directory;
    private final List<Source> sources = new ArrayList<>();

    public TestCompanyKeyLoader(
            @Value("${signing.test-certs.directory:" + DEFAULT_DIRECTORY + "}") String directory,
            Environment environment) {
        this.directory = Paths.get(StringUtils.hasText(directory) ? directory : DEFAULT_DIRECTORY)
                .toAbsolutePath();
        for (int i = 0; i < MAX_SOURCES; i++) {
            String prefix = "signing.test-certs.sources[" + i + "].";
            String url = environment.getProperty(prefix + "url");
            if (StringUtils.hasText(url)) {
                sources.add(new Source(i, url.trim(),
                        environment.getProperty(prefix + "password"),
                        environment.getProperty(prefix + "serialnumber")));
            }
        }

        LOGGER.info("TestKurum mühürleri: dizin={}, ayardan gelenler={}", this.directory, sources);
    }

    /**
     * @throws SignatureException mühür yoksa {@code TEST_CERT_NOT_FOUND}, adresinden
     *                            indirilemediyse {@code TEST_CERT_DOWNLOAD_FAILED}, parolası
     *                            ya da mükellefi tutmuyorsa {@code TEST_CERT_INVALID}
     */
    KeyStore.PrivateKeyEntry load(TestCompany testCompany) {
        KeyStore.PrivateKeyEntry entry = find(testCompany);
        if (isExpired(entry)) {
            LOGGER.warn("{} test mührünün süresi {} tarihinde doldu.", testCompany, expiryOf(entry));
        }
        return entry;
    }

    private KeyStore.PrivateKeyEntry find(TestCompany testCompany) {
        String serialNumber = testCompany.getSerialNumber();
        List<Source> candidates = new ArrayList<>();
        for (Source source : sources) {
            if (serialNumber.equals(source.serialNumber)) {
                return open(source);
            }
            if (source.serialNumber == null) {
                candidates.add(source);
            }
        }
        // Önce diskte olanlar: indirilmesi gereken bir mühür, hazır olanı bekletmesin.
        candidates.sort(Comparator.comparing(
                source -> source.isRemote() && !Files.isRegularFile(downloadTarget(source))));

        SignatureException failure = null;
        for (Source source : candidates) {
            try {
                KeyStore.PrivateKeyEntry entry = open(source);
                if (serialNumber.equals(serialNumberOf(entry))) {
                    return entry;
                }
            } catch (SignatureException e) {
                LOGGER.error("Test mührü açılamadı: {}", e.getMessage());
                failure = failure == null ? e : failure;
            }
        }
        if (failure == null) {
            return loadFromDirectory(testCompany);
        }

        // Açılamayan mührün kimin olduğu bilinmiyor: dizinde geçerli mührü olan kurum
        // etkilenmesin, olmayana asıl neden söylensin.
        KeyStore.PrivateKeyEntry entry;
        try {
            entry = loadFromDirectory(testCompany);
        } catch (SignatureException e) {
            throw failure;
        }
        if (isExpired(entry)) {
            throw failure;
        }
        return entry;
    }

    private KeyStore.PrivateKeyEntry loadFromDirectory(TestCompany testCompany) {
        Path known = directory.resolve(testCompany.getPfxFileName());
        KeyStore.PrivateKeyEntry latest = null;
        if (Files.isRegularFile(known)) {
            latest = openPfx(readFile(known), testCompany.getPfxPassword(), testCompany.getAlias(), known.toString());
            if (!isExpired(latest)) {
                return latest;
            }
        }

        List<Path> unreadable = new ArrayList<>();
        for (Path file : pfxFilesIn(directory)) {
            String password = passwordIn(file.getFileName().toString());
            try {
                KeyStore.PrivateKeyEntry entry = password == null ? null
                        : openPfx(readFile(file), password, DEFAULT_ALIAS, file.toString());
                if (entry == null) {
                    unreadable.add(file.getFileName());
                } else if (testCompany.getSerialNumber().equals(serialNumberOf(entry))
                        && (latest == null || expiryOf(entry).after(expiryOf(latest)))) {
                    latest = entry;
                }
            } catch (SignatureException e) {
                unreadable.add(file.getFileName());
            }
        }
        if (latest == null) {
            throw new SignatureException("TEST_CERT_NOT_FOUND",
                    "Test kurum PFX dosyası bulunamadı: " + known + ". Dizinde " + testCompany.getSerialNumber()
                            + " mükellefinin başka mührü de yok"
                            + (unreadable.isEmpty() ? "" : " (adındaki parolayla açılamayanlar: " + unreadable + ")")
                            + ". 'resources/test-certs/README.md' içindeki kurulum adımlarını izleyin.");
        }
        return latest;
    }

    private KeyStore.PrivateKeyEntry open(Source source) {
        String password = source.password();
        if (!source.isRemote()) {
            return checkOwner(source, openPfx(readFile(source.file()), password, DEFAULT_ALIAS, source.toString()));
        }

        Path saved = downloadTarget(source);
        if (Files.isRegularFile(saved)) {
            try {
                KeyStore.PrivateKeyEntry entry = checkOwner(source,
                        openPfx(readFile(saved), password, DEFAULT_ALIAS, saved.toString()));
                if (!isExpired(entry)) {
                    return entry;
                }
                LOGGER.info("Kayıtlı test mührünün süresi dolmuş, yeniden indiriliyor: {}", source);
            } catch (SignatureException e) {
                LOGGER.warn("Kayıtlı test mührü kullanılamıyor, yeniden indiriliyor: {}", e.getMessage());
            }
        }

        byte[] pfx = download(source);
        KeyStore.PrivateKeyEntry entry = checkOwner(source, openPfx(pfx, password, DEFAULT_ALIAS, source.toString()));
        save(pfx, saved, source);
        return entry;
    }

    private static KeyStore.PrivateKeyEntry checkOwner(Source source, KeyStore.PrivateKeyEntry entry) {
        String serialNumber = serialNumberOf(entry);
        if (serialNumber == null && source.serialNumber == null) {
            throw invalid("Mühürde mükellefin serial number'ı yok, " + source.variable("SERIALNUMBER")
                    + " ile verin: " + source, null);
        }
        if (serialNumber != null && source.serialNumber != null && !serialNumber.equals(source.serialNumber)) {
            throw invalid("Mühür " + serialNumber + " mükellefine ait, ayarda " + source.serialNumber
                    + " yazıyor: " + source, null);
        }

        String owner = source.serialNumber != null ? source.serialNumber : serialNumber;
        if (Arrays.stream(TestCompany.values()).noneMatch(c -> c.getSerialNumber().equals(owner))) {
            LOGGER.warn("{} mührü kullanılmayacak, seçilebilen test kurumları: {}",
                    owner, Arrays.toString(TestCompany.values()));
        }
        return entry;
    }

    /** Ad, adresin özetini taşır: ayardaki adres değişince eski dosya kullanılmaz. */
    private Path downloadTarget(Source source) {
        String name = source.location().replaceFirst(".*/", "").replaceAll("[^A-Za-z0-9._@-]", "_");
        String hash = DigestUtils.md5DigestAsHex(source.url.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        return directory.resolve(DOWNLOAD_DIRECTORY).resolve(hash + "-" + name);
    }

    private static void save(byte[] pfx, Path target, Source source) {
        try {
            Files.createDirectories(target.getParent());
            Path temporary = Files.createTempFile(target.getParent(), "download", ".tmp");
            try {
                Files.write(temporary, pfx);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            LOGGER.info("Test mührü indirildi: {} → {}", source, target);
        } catch (IOException e) {
            LOGGER.warn("Test mührü diske kaydedilemedi, sonraki istekte yeniden indirilecek: {} ({})",
                    target, e.toString());
        }
    }

    private static List<Path> pfxFilesIn(Path directory) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, file ->
                file.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.(pfx|p12)")
                        && Files.isRegularFile(file))) {
            stream.forEach(files::add);
        } catch (IOException | DirectoryIteratorException e) {
            LOGGER.warn("Test mührü dizini okunamadı: {} ({})", directory, e.toString());
        }
        return files;
    }

    private static Date expiryOf(KeyStore.PrivateKeyEntry entry) {
        return ((X509Certificate) entry.getCertificate()).getNotAfter();
    }

    private static boolean isExpired(KeyStore.PrivateKeyEntry entry) {
        return expiryOf(entry).before(new Date());
    }

    /** @return Dosya adının sonundaki {@code _parola.pfx}; yoksa null */
    private static String passwordIn(String fileName) {
        Matcher matcher = PASSWORD_IN_FILE_NAME.matcher(fileName);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** @return Sertifika konusundaki SERIALNUMBER (mali mühürde VKN/TCKN); yoksa null */
    private static String serialNumberOf(KeyStore.PrivateKeyEntry entry) {
        X500Principal subject = ((X509Certificate) entry.getCertificate()).getSubjectX500Principal();
        try {
            String name = subject.getName(X500Principal.RFC2253,
                    Collections.singletonMap(SERIAL_NUMBER_OID, "SERIALNUMBER"));
            for (Rdn rdn : new LdapName(name).getRdns()) {
                if ("SERIALNUMBER".equalsIgnoreCase(rdn.getType())) {
                    return rdn.getValue().toString().trim();
                }
            }
            return null;
        } catch (InvalidNameException e) {
            return null;
        }
    }

    private static byte[] readFile(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new SignatureException("TEST_CERT_NOT_FOUND",
                    "Test kurum PFX dosyası bulunamadı: " + file
                            + ". 'resources/test-certs/README.md' içindeki kurulum adımlarını izleyin.");
        }
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw invalid("Test kurum PFX dosyası okunamadı: " + file, e);
        }
    }

    private static byte[] download(Source source) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(source.url).toURL().openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status);
            }
            try (InputStream in = connection.getInputStream()) {
                return readAtMost(in, MAX_DOWNLOAD_BYTES);
            }
        } catch (IOException e) {
            throw new SignatureException("TEST_CERT_DOWNLOAD_FAILED",
                    "Test kurum PFX dosyası indirilemedi: " + source + " (" + e.getMessage() + ")", e);
        } catch (IllegalArgumentException e) {
            // Asıl hata adresi sorgu dizesiyle birlikte yazar; loga geçmesin.
            throw invalid("Mühür adresi geçersiz: " + source, null);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static byte[] readAtMost(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            content.write(buffer, 0, read);
            if (content.size() > limit) {
                throw new IOException("dosya " + limit + " bayttan büyük");
            }
        }
        return content.toByteArray();
    }

    private static KeyStore.PrivateKeyEntry openPfx(byte[] pfx, String password, String preferredAlias, String origin) {
        char[] pin = password.toCharArray();
        try {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(new ByteArrayInputStream(pfx), pin);
            return (KeyStore.PrivateKeyEntry) keyStore.getEntry(
                    resolveKeyAlias(keyStore, preferredAlias, origin), new KeyStore.PasswordProtection(pin));
        } catch (IOException | GeneralSecurityException e) {
            throw invalid("Mühür açılamadı, parola yanlış ya da dosya PFX değil: " + origin, e);
        }
    }

    /**
     * PFX içindeki key entry alias'ını çözer. Kamu SM convention'ı alias
     * {@code "1"}'dir; ancak aynı JVM'de daha önce
     * {@code KeyStoreLoaderService} çalışıp BouncyCastle'ı priority 1
     * kurduysa PKCS12 reader friendlyName yerine localKeyId hex'ini alias
     * yapar (bkz. E2eSigningMaterialFactory notu). Test PFX'lerinde tek key
     * entry olduğundan bilinen alias bulunamazsa iterasyonla ilk key entry
     * kullanılır — provider sırasından bağımsız sağlamlık.
     */
    private static String resolveKeyAlias(KeyStore keyStore, String preferredAlias, String origin)
            throws GeneralSecurityException {
        if (keyStore.isKeyEntry(preferredAlias)) {
            return preferredAlias;
        }

        Enumeration<String> aliases = keyStore.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (keyStore.isKeyEntry(alias)) {
                LOGGER.debug("Tercih edilen alias '{}' bulunamadı; PFX içindeki tek key entry "
                        + "alias'ı kullanılıyor: '{}' ({})", preferredAlias, alias, origin);
                return alias;
            }
        }

        throw new SignatureException("TEST_CERT_NOT_FOUND",
                "PFX içinde key entry bulunamadı: " + origin);
    }

    private static SignatureException invalid(String message, Exception cause) {
        return new SignatureException("TEST_CERT_INVALID", message, cause);
    }

    /** Ayardan gelen bir mühür. */
    private static final class Source {
        private final int index;
        private final String url;
        private final String password;
        private final String serialNumber;

        private Source(int index, String url, String password, String serialNumber) {
            this.index = index;
            this.url = url;
            this.password = password;
            this.serialNumber = StringUtils.hasText(serialNumber) ? serialNumber.trim() : null;
        }

        private boolean isRemote() {
            return url.regionMatches(true, 0, "http://", 0, 7) || url.regionMatches(true, 0, "https://", 0, 8);
        }

        private Path file() {
            try {
                return Paths.get(url).toAbsolutePath();
            } catch (InvalidPathException e) {
                throw invalid("Mührün dosya yolu geçersiz: " + this, e);
            }
        }

        private String password() {
            if (StringUtils.hasText(password)) {
                return password;
            }
            String fromName = passwordIn(location());
            if (fromName != null) {
                return fromName;
            }
            throw invalid("Mührün parolası dosya adında yok, " + variable("PASSWORD") + " ile verin: " + this, null);
        }

        private String variable(String name) {
            return "SIGNING_TEST_CERTS_SOURCES_" + index + "_" + name;
        }

        /** Sorgu dizesi ve kullanıcı bilgisi atılmış adres: bunlar erişim anahtarı taşıyabilir. */
        private String location() {
            return isRemote() ? url.replaceFirst("[?#].*", "").replaceFirst("//[^/@]*@", "//") : url;
        }

        @Override
        public String toString() {
            return "sources[" + index + "] " + location();
        }
    }
}
