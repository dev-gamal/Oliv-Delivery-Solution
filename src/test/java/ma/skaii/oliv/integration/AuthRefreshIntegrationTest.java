package ma.skaii.oliv.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import ma.skaii.oliv.controller.AuthController;
import ma.skaii.oliv.domain.enums.RoleUtilisateur;
import ma.skaii.oliv.dto.auth.LoginRequest;
import ma.skaii.oliv.dto.auth.RegisterRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthRefreshIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Test
    @DisplayName("Refresh token rotation + replay detection revokes entire family")
    void refreshReplay_RevokesFamily() throws Exception {
        RegisterRequest reg = new RegisterRequest(
                "Test Refresh", "0691000001", "refresh1@oliv.ma", "Password123!", RoleUtilisateur.EXPEDITEUR_PARTICULIER, true
        );
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg)))
                .andExpect(status().isCreated());

        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("0691000001", "Password123!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();

        Cookie originalCookie = loginResult.getResponse().getCookie(AuthController.REFRESH_COOKIE_NAME);
        assertThat(originalCookie).isNotNull();
        assertThat(originalCookie.isHttpOnly()).isTrue();

        // 1st refresh with original cookie succeeds and rotates cookie
        MvcResult firstRefresh = mockMvc.perform(post("/api/auth/refresh")
                        .cookie(originalCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();

        Cookie rotatedCookie = firstRefresh.getResponse().getCookie(AuthController.REFRESH_COOKIE_NAME);
        assertThat(rotatedCookie).isNotNull();
        assertThat(rotatedCookie.getValue()).isNotEqualTo(originalCookie.getValue());

        // Replay with the original cookie fails (401) and kills the whole family
        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(originalCookie))
                .andExpect(status().isUnauthorized());

        // Even the rotated cookie from the compromised family is now rejected
        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(rotatedCookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Logout invalidates refresh token family in DB")
    void logout_InvalidatesRefreshToken() throws Exception {
        RegisterRequest reg = new RegisterRequest(
                "Test Logout", "0692000002", "logout2@oliv.ma", "Password123!", RoleUtilisateur.LIVREUR, true
        );
        MvcResult registerResult = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reg)))
                .andExpect(status().isCreated())
                .andReturn();

        Cookie cookie = registerResult.getResponse().getCookie(AuthController.REFRESH_COOKIE_NAME);
        assertThat(cookie).isNotNull();

        mockMvc.perform(post("/api/auth/logout")
                        .cookie(cookie))
                .andExpect(status().isNoContent());

        // Using a copied cookie after logout must return 401
        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(cookie))
                .andExpect(status().isUnauthorized());
    }
}
