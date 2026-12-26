package io.mersel.dss.signer.api.services.certificate;

import com.sun.net.httpserver.HttpServer;
import eu.europa.esig.dss.spi.validation.CertificateVerifier;
import io.mersel.dss.signer.api.config.SignatureConfiguration;
import io.mersel.dss.signer.api.models.configurations.SignatureServiceConfiguration;
import io.mersel.dss.signer.api.services.KamusmRootCertificateService;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AccessDescription;
import org.bouncycastle.asn1.x509.AuthorityInformationAccess;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Issuer sertifikası indirmesinin süresiz beklemediğini doğrular: sertifika
 * deposu bağlantıyı kabul edip yanıt vermezse imza da açılış da takılmamalı.
 */
@DisplayName("Issuer sertifikası indirme")
class IssuerCertificateDownloadTest {

    private static final X500Name ROOT = new X500Name("CN=Test Root");
    private static final X500Name LEAF = new X500Name("CN=Test Leaf");

    private static KeyPair keys;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
    }

    @Test
    @DisplayName("Depo yanıt vermezse süre sınırında vazgeçilir, zincir eldeki sertifikayla döner")
    void unresponsiveRepositoryDoesNotBlock() throws Exception {
        // accept() çağrılmaz: bağlantı işletim sistemi kuyruğunda kurulur, yanıt hiç gelmez.
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            X509Certificate leaf = certificate(LEAF, "http://127.0.0.1:" + silent.getLocalPort() + "/root.crt");
            OnlineCertificateChainProvider provider =
                    new OnlineCertificateChainProvider(new IssuerCertificateDataLoader(500, 500));

            List<X509Certificate> chain = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> provider.buildChain(leaf));

            assertEquals(Collections.singletonList(leaf), chain);
        }
    }

    @Test
    @DisplayName("Depo yanıt verirse issuer zincire eklenir")
    void issuerIsDownloaded() throws Exception {
        X509Certificate root = certificate(ROOT, null);
        byte[] body = root.getEncoded();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/root.crt", exchange -> {
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            X509Certificate leaf = certificate(LEAF, "http://127.0.0.1:" + server.getAddress().getPort() + "/root.crt");

            assertEquals(Arrays.asList(leaf, root), new OnlineCertificateChainProvider().buildChain(leaf));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("İmza sırasındaki indirme de süre sınırlı indiriciyi kullanır")
    void verifierUsesBoundedLoader() {
        KamusmRootCertificateService roots = mock(KamusmRootCertificateService.class);
        when(roots.getTrustedRootTokens()).thenReturn(Collections.emptyList());
        SignatureServiceConfiguration config = new SignatureServiceConfiguration();
        ReflectionTestUtils.setField(config, "xadesSigningTimeZone", "+03:00");

        CertificateVerifier verifier = new SignatureConfiguration(config, roots).certificateVerifier();

        Object loader = ReflectionTestUtils.getField(verifier.getAIASource(), "dataLoader");
        IssuerCertificateDataLoader bounded = (IssuerCertificateDataLoader) loader;
        assertTrue(bounded.getConnectTimeout() > 0 && bounded.getReadTimeout() > 0);
    }

    private static X509Certificate certificate(X500Name subject, String issuerUrl) throws Exception {
        Date now = new Date();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(ROOT, BigInteger.valueOf(now.getTime()),
                new Date(now.getTime() - 60_000), new Date(now.getTime() + 3_600_000), subject, keys.getPublic());
        if (issuerUrl != null) {
            builder.addExtension(Extension.authorityInfoAccess, false, new AuthorityInformationAccess(
                    AccessDescription.id_ad_caIssuers, new GeneralName(GeneralName.uniformResourceIdentifier, issuerUrl)));
        }
        return new JcaX509CertificateConverter().getCertificate(
                builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(keys.getPrivate())));
    }
}
