package com.simon.ledger.controller;

import com.simon.ledger.dto.req.SelfAccountDeletionReq;
import com.simon.ledger.dto.resp.AdminAccountDeletionPreviewResp;
import com.simon.ledger.service.AuthService;
import com.simon.ledger.service.impl.AdminAccountDeletionExecutor;
import com.simon.ledger.service.impl.AdminAccountDeletionService;
import com.simon.ledger.service.impl.AuthRateLimiter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AuthSelfServiceContractTests {

    @Mock private AuthService authService;
    @Mock private AuthRateLimiter authRateLimiter;
    @Mock private AdminAccountDeletionService deletionPreviewService;
    @Mock private AdminAccountDeletionExecutor deletionExecutor;

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new AuthController(
                authService, authRateLimiter, deletionPreviewService, deletionExecutor)).build();
    }

    @Test
    void passwordChangeRequiresOldAndEightCharacterNewPassword() throws Exception {
        mvc().perform(put("/api/auth/password")
                        .contentType("application/json")
                        .content("{\"oldPassword\":\"old-pass\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest());

        mvc().perform(put("/api/auth/password")
                        .contentType("application/json")
                        .content("{\"oldPassword\":\"old-pass\",\"newPassword\":\"12345678\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        verify(authService).changePassword(any());
    }

    @Test
    void deletionPreviewReturnsCurrentAccountImpact() throws Exception {
        AdminAccountDeletionPreviewResp preview = new AdminAccountDeletionPreviewResp();
        preview.setUserUuid("target");
        preview.setFingerprint("fingerprint");
        when(deletionPreviewService.previewSelf()).thenReturn(preview);

        mvc().perform(get("/api/auth/me/deletion-preview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userUuid").value("target"))
                .andExpect(jsonPath("$.data.fingerprint").value("fingerprint"));
    }

    @Test
    void selfDeletionRequiresPasswordAndTypedConfirmation() throws Exception {
        mvc().perform(delete("/api/auth/me")
                        .contentType("application/json")
                        .content("{\"fingerprint\":\"hash\",\"confirmUuid\":\"target\",\"successors\":[]}"))
                .andExpect(status().isBadRequest());

        mvc().perform(delete("/api/auth/me")
                        .contentType("application/json")
                        .content("{\"fingerprint\":\"hash\",\"confirmUuid\":\"target\",\"successors\":[],\"password\":\"old-pass\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<SelfAccountDeletionReq> request = ArgumentCaptor.forClass(SelfAccountDeletionReq.class);
        verify(deletionExecutor).deleteSelf(request.capture());
        assertEquals("old-pass", request.getValue().getPassword());
        assertEquals("target", request.getValue().getConfirmUuid());
    }
}
