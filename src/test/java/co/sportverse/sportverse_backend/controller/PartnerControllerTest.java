package co.sportverse.sportverse_backend.controller;

import co.sportverse.sportverse_backend.dto.CancellationStats;
import co.sportverse.sportverse_backend.repository.PartnerRepository;
import co.sportverse.sportverse_backend.service.BookingService;
import co.sportverse.sportverse_backend.service.PartnerTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(PartnerController.class)
@Import(PartnerTokenService.class)
@TestPropertySource(properties = "PARTNER_TOKEN_SECRET=test-only-secret-test-only-secret")
class PartnerControllerTest {
    @Autowired MockMvc mvc;
    @Autowired PartnerTokenService tokens;
    @MockitoBean BookingService bookings;
    @MockitoBean PartnerRepository partners;

    @Test
    void needsSignIn() throws Exception {
        mvc.perform(get("/api/partners/me/cancellations")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/partners/me/cancellations").header("Authorization", "Bearer x.y")).andExpect(status().isUnauthorized());
        verify(bookings, never()).getCancellationsThisWeek(any());
    }

    @Test
    void returnsTheSignedInPartnersNumbers() throws Exception {
        when(bookings.getCancellationsThisWeek("owner")).thenReturn(new CancellationStats(3, 2900));
        mvc.perform(get("/api/partners/me/cancellations").header("Authorization", "Bearer " + tokens.issue("owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(3))
                .andExpect(jsonPath("$.data.amount").value(2900));
    }
}
