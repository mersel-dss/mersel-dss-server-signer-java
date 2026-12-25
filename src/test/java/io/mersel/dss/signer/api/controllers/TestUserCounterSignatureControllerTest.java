package io.mersel.dss.signer.api.controllers;

import io.mersel.dss.signer.api.dtos.TestCertificateDto;
import io.mersel.dss.signer.api.exceptions.SignatureException;
import io.mersel.dss.signer.api.models.SignResponse;
import io.mersel.dss.signer.api.services.metrics.SignatureMetrics;
import io.mersel.dss.signer.api.services.signature.xades.TestCertificateStore;
import io.mersel.dss.signer.api.services.signature.xades.TestUserCounterSignatureService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;
import java.util.Date;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TestUserCounterSignatureControllerTest {

    private final TestUserCounterSignatureService service = mock(TestUserCounterSignatureService.class);
    private final TestCertificateStore certificates = mock(TestCertificateStore.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestUserCounterSignatureController(
            service, certificates, new SignatureMetrics(new SimpleMeterRegistry()))).build();

    @Test
    @DisplayName("Mühür, mükellefinin serial number'ı ile seçilir; bilinen kurumlarla sınırlı değildir")
    void signsWithAnySerialNumber() throws Exception {
        when(service.counterSign(any(), anyString())).thenReturn(new SignResponse(new byte[]{'x'}, "imza"));

        mvc.perform(request().param("serialNumber", " 1234561232 ")).andExpect(status().isOk());

        verify(service).counterSign(any(), eq("1234561232"));
    }

    @Test
    @DisplayName("Eski testCompany adları çalışmaya devam eder")
    void acceptsLegacyTestCompany() throws Exception {
        when(service.counterSign(any(), anyString())).thenReturn(new SignResponse(new byte[]{'x'}, "imza"));

        mvc.perform(request().param("testCompany", "TestKurum3")).andExpect(status().isOk());

        verify(service).counterSign(any(), eq("1234567803"));
    }

    @Test
    @DisplayName("Mükellef verilmezse ya da biçimi bozuksa 400")
    void rejectsMissingSerialNumber() throws Exception {
        mvc.perform(request()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mvc.perform(request().param("serialNumber", "1234\n5")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    @DisplayName("Mühür hataları kendi koduyla döner: indirilemedi 502, bulunamadı 400")
    void mapsCertificateErrors() throws Exception {
        when(service.counterSign(any(), anyString()))
                .thenThrow(new SignatureException("TEST_CERT_DOWNLOAD_FAILED", "indirilemedi"))
                .thenThrow(new SignatureException("TEST_CERT_NOT_FOUND", "yok"));

        mvc.perform(request().param("serialNumber", "1234561232")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("TEST_CERT_DOWNLOAD_FAILED"));
        mvc.perform(request().param("serialNumber", "1234561232")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TEST_CERT_NOT_FOUND"));
    }

    @Test
    @DisplayName("Verilen mühürler listelenir")
    void listsCertificates() throws Exception {
        TestCertificateDto certificate = new TestCertificateDto();
        certificate.setSerialNumber("1234561232");
        certificate.setUsable(true);
        certificate.setValidTo(new Date(0));
        when(certificates.list()).thenReturn(Collections.singletonList(certificate));

        mvc.perform(get("/v1/testusercountersign/certificates")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].serialNumber").value("1234561232"))
                .andExpect(jsonPath("$[0].usable").value(true))
                .andExpect(jsonPath("$[0].validTo").value("1970-01-01T00:00:00Z"))
                .andExpect(jsonPath("$[0].errorCode").doesNotExist());
    }

    private static MockMultipartHttpServletRequestBuilder request() {
        MockMultipartHttpServletRequestBuilder request = multipart("/v1/testusercountersign")
                .file(new MockMultipartFile("document", "hr.xml", "application/xml", new byte[]{'x'}));
        request.accept(MediaType.APPLICATION_JSON, MediaType.APPLICATION_XML);
        return request;
    }
}
