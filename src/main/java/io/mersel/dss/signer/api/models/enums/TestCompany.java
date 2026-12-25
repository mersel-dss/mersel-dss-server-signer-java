package io.mersel.dss.signer.api.models.enums;

import java.util.Arrays;

/**
 * {@code /v1/testusercountersign} isteğindeki eski {@code testCompany}
 * değerleri. Yalnız bu alanı kullanan istemciler için duruyor; yeni istemciler
 * mükellefi {@code serialNumber} ile verir.
 *
 * <p>Buraya yeni değer eklenmez: mühürler ve parolaları kodda tanımlı değildir,
 * dışarıdan verilen her mühür serial number'ıyla seçilebilir (bkz.
 * {@link io.mersel.dss.signer.api.services.signature.xades.TestCertificateStore}).</p>
 */
public enum TestCompany {

    TestKurum17("12345678917"),
    TestKurum2("1234567802"),
    TestKurum3("1234567803");

    private final String serialNumber;

    TestCompany(String serialNumber) {
        this.serialNumber = serialNumber;
    }

    /** Mükellefin VKN/TCKN'si; mührün sertifikasında SERIALNUMBER olarak yazar. */
    public String getSerialNumber() {
        return serialNumber;
    }

    /** @return Ölçüm etiketi: bilinen adlardan biri ya da {@code Other}; her VKN ayrı seri açmasın */
    public static String labelOf(String serialNumber) {
        return Arrays.stream(values())
                .filter(company -> company.serialNumber.equals(serialNumber))
                .map(Enum::name).findFirst().orElse("Other");
    }
}
