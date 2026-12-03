package ma.skaii.oliv.controller;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import ma.skaii.oliv.dto.auth.AuthResponse;
import ma.skaii.oliv.dto.auth.LoginRequest;
import ma.skaii.oliv.dto.auth.RegisterRequest;
import ma.skaii.oliv.security.JwtService;
import ma.skaii.oliv.service.AuthService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@SecurityRequirements
public class AuthController {

    public static final String REFRESH_COOKIE_NAME = "oliv_refresh_token";
    private static final int REFRESH_MAX_PER_MINUTE = 30;

    private final AuthService authService;
    private final JwtService jwtService;

    @Value("${oliv.security.jwt.cookie-secure:false}")
    private boolean cookieSecure;

    @Value("${oliv.security.jwt.cookie-same-site:Lax}")
    private String cookieSameSite;

    private final Map<String, RateWindow> refreshRateLimits = new ConcurrentHashMap<>();

    private record RateWindow(long windowMinute, AtomicInteger count) {}

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthService.AuthTokens tokens = authService.registerWithRefresh(request, httpRequest.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(tokens.refreshToken(), jwtService.getRefreshExpirationSeconds()).toString())
                .body(tokens.response());
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthService.AuthTokens tokens = authService.loginWithRefresh(request);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(tokens.refreshToken(), jwtService.getRefreshExpirationSeconds()).toString())
                .body(tokens.response());
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String refreshToken,
            HttpServletRequest httpRequest
    ) {
        if (isRefreshRateLimited(resolveClientIp(httpRequest))) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        try {
            AuthService.AuthTokens tokens = authService.refreshSession(refreshToken);
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(tokens.refreshToken(), jwtService.getRefreshExpirationSeconds()).toString())
                    .body(tokens.response());
        } catch (RuntimeException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie("", 0).toString())
                    .build();
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String refreshToken
    ) {
        authService.logout(refreshToken);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie("", 0).toString())
                .build();
    }

    private ResponseCookie buildRefreshCookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, value)
                .httpOnly(true)
                .secure(cookieSecure)
                .path("/api/auth")
                .sameSite(cookieSameSite)
                .maxAge(maxAgeSeconds)
                .build();
    }

    private boolean isRefreshRateLimited(String clientIp) {
        long currentMinute = Instant.now().getEpochSecond() / 60;
        RateWindow window = refreshRateLimits.compute(clientIp, (k, existing) -> {
            if (existing == null || existing.windowMinute() != currentMinute) {
                return new RateWindow(currentMinute, new AtomicInteger(1));
            }
            existing.count().incrementAndGet();
            return existing;
        });
        if (refreshRateLimits.size() > 10000) {
            refreshRateLimits.entrySet().removeIf(e -> e.getValue().windowMinute() < currentMinute);
        }
        return window.count().get() > REFRESH_MAX_PER_MINUTE;
    }

    private static String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
