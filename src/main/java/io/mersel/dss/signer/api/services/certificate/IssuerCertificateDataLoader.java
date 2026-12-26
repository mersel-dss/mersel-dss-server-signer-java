package io.mersel.dss.signer.api.services.certificate;

import eu.europa.esig.dss.spi.client.http.NativeHTTPDataLoader;

/**
 * Issuer (üst) sertifikalarını AIA adresinden süre sınırıyla indirir.
 *
 * <p>DSS'in varsayılan indiricisinde süre sınırı yoktur: sertifika deposu
 * bağlantıyı kabul edip yanıt vermezse imza isteği ya da servisin açılışı
 * bağlantı kopana kadar bekler.</p>
 */
public class IssuerCertificateDataLoader extends NativeHTTPDataLoader {

    private static final long serialVersionUID = 1L;

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 10_000;

    public IssuerCertificateDataLoader() {
        this(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    IssuerCertificateDataLoader(int connectTimeoutMs, int readTimeoutMs) {
        setConnectTimeout(connectTimeoutMs);
        setReadTimeout(readTimeoutMs);
    }
}
