package io.mersel.dss.signer.api.dtos;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Date;

/** {@code /v1/testusercountersign}'a verilmiş bir test mührü. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Karşı imza için verilmiş bir test mührü")
public class TestCertificateDto {

    @Schema(description = "Mührün mükellefi (VKN/TCKN). Karşı imza isteğindeki 'serialNumber' budur; "
            + "sertifikanın seri numarası değildir. Mühür açılamadıysa ve ayarda verilmediyse yazılmaz.",
            example = "1234567803")
    private String serialNumber;

    @Schema(description = "Mühür açıldı ve süresi dolmadı", example = "true")
    private boolean usable;

    @Schema(example = "CN=Test Kurum Üç, SERIALNUMBER=1234567803")
    private String subject;

    private String issuer;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss'Z'", timezone = "UTC")
    private Date validFrom;

    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss'Z'", timezone = "UTC")
    private Date validTo;

    @Schema(description = "Mührün geldiği ayar", example = "SIGNING_TEST_CERTS_SOURCES_0_URL")
    private String source;

    @Schema(description = "Mührün adresi ya da dosya adı; addaki parola gizlenir",
            example = "testkurum03_ec384@test.com.tr_***.pfx")
    private String location;

    @Schema(description = "Mühür açılamadıysa nedeni", example = "TEST_CERT_DOWNLOAD_FAILED")
    private String errorCode;

    private String errorMessage;

    public String getSerialNumber() {
        return serialNumber;
    }

    public void setSerialNumber(String serialNumber) {
        this.serialNumber = serialNumber;
    }

    public boolean isUsable() {
        return usable;
    }

    public void setUsable(boolean usable) {
        this.usable = usable;
    }

    public String getSubject() {
        return subject;
    }

    public void setSubject(String subject) {
        this.subject = subject;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public Date getValidFrom() {
        return validFrom;
    }

    public void setValidFrom(Date validFrom) {
        this.validFrom = validFrom;
    }

    public Date getValidTo() {
        return validTo;
    }

    public void setValidTo(Date validTo) {
        this.validTo = validTo;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(String errorCode) {
        this.errorCode = errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }
}
