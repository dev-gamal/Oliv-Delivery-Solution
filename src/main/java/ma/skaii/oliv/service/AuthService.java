package ma.skaii.oliv.service;

import lombok.RequiredArgsConstructor;
import ma.skaii.oliv.domain.entity.AcceptationCondition;
import ma.skaii.oliv.domain.entity.RefreshToken;
import ma.skaii.oliv.domain.entity.Utilisateur;
import ma.skaii.oliv.domain.enums.RoleUtilisateur;
import ma.skaii.oliv.domain.enums.StatutCompte;
import ma.skaii.oliv.dto.auth.AuthResponse;
import ma.skaii.oliv.dto.auth.LoginRequest;
import ma.skaii.oliv.dto.auth.RegisterRequest;
import ma.skaii.oliv.repository.AcceptationConditionRepository;
import ma.skaii.oliv.repository.RefreshTokenRepository;
import ma.skaii.oliv.repository.UtilisateurRepository;
import ma.skaii.oliv.security.CustomUserDetails;
import ma.skaii.oliv.security.JwtService;
import ma.skaii.oliv.service.exception.BusinessRuleException;
import ma.skaii.oliv.service.exception.ForbiddenAccessException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UtilisateurRepository utilisateurRepository;
    private final AcceptationConditionRepository acceptationConditionRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;

    public record AuthTokens(AuthResponse response, String refreshToken) {}

    @Transactional
    public AuthResponse register(RegisterRequest request, String adresseIp) {
        return registerWithRefresh(request, adresseIp).response();
    }

    @Transactional
    public AuthTokens registerWithRefresh(RegisterRequest request, String adresseIp) {
        if (request.role() == RoleUtilisateur.ADMIN
                || request.role() == RoleUtilisateur.FINANCE
                || request.role() == RoleUtilisateur.OPERATEUR_DISPATCH) {
            throw new BusinessRuleException("Inscription publique interdite pour les rôles internes.");
        }

        if (utilisateurRepository.findByTelephone(request.telephone()).isPresent()) {
            throw new BusinessRuleException("Ce numéro de téléphone est déjà utilisé.");
        }
        if (request.email() != null && utilisateurRepository.findByEmail(request.email()).isPresent()) {
            throw new BusinessRuleException("Cette adresse e-mail est déjà utilisée.");
        }

        Utilisateur utilisateur = Utilisateur.builder()
                .nomComplet(request.nomComplet())
                .telephone(request.telephone())
                .email(request.email())
                .motDePasseHash(passwordEncoder.encode(request.motDePasse()))
                .role(request.role())
                .statut(StatutCompte.ACTIF)
                .build();

        Utilisateur saved = utilisateurRepository.save(utilisateur);

        // Traçabilité juridique de l'acceptation des CGU (Section 12.1 & 14.2)
        String typeCgu = request.role() == RoleUtilisateur.LIVREUR ? "CGU_LIVREUR" : "CGU_EXPEDITEUR";
        acceptationConditionRepository.save(AcceptationCondition.builder()
                .utilisateur(saved)
                .typeDocument(typeCgu)
                .versionDocument("v3.0-2026-10")
                .dateAcceptation(OffsetDateTime.now())
                .adresseIp(adresseIp)
                .build());

        return issueNewFamily(saved);
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        return loginWithRefresh(request).response();
    }

    @Transactional
    public AuthTokens loginWithRefresh(LoginRequest request) {
        Authentication auth = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.identifiant(), request.motDePasse())
        );

        Utilisateur utilisateur = ((CustomUserDetails) auth.getPrincipal()).getUtilisateur();
        return issueNewFamily(utilisateur);
    }

    /**
     * Rotation d'un refresh token avec détection de réutilisation (replay).
     * noRollbackFor garantit que la révocation de toute la famille est bien persistée en cas de replay.
     */
    @Transactional(noRollbackFor = ForbiddenAccessException.class)
    public AuthTokens refreshSession(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new ForbiddenAccessException("Session expirée : jeton de rafraîchissement absent.");
        }

        OffsetDateTime now = OffsetDateTime.now();
        String tokenHash = sha256Hex(rawRefreshToken);

        RefreshToken stored = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new ForbiddenAccessException("Jeton de rafraîchissement inconnu."));

        // Replay détecté : ce jeton avait déjà été consommé ou révoqué -> invalider toute la famille
        if (stored.getRevokedAt() != null) {
            refreshTokenRepository.revokeFamily(stored.getFamilyId(), now);
            throw new ForbiddenAccessException("Réutilisation de jeton détectée : session révoquée.");
        }

        if (stored.getExpiresAt().isBefore(now)) {
            stored.setRevokedAt(now);
            refreshTokenRepository.save(stored);
            throw new ForbiddenAccessException("Jeton de rafraîchissement expiré.");
        }

        Utilisateur utilisateur = stored.getUtilisateur();
        if (utilisateur.getStatut() == StatutCompte.SUSPENDU || utilisateur.getStatut() == StatutCompte.DESACTIVE) {
            refreshTokenRepository.revokeFamily(stored.getFamilyId(), now);
            throw new ForbiddenAccessException("Compte suspendu ou désactivé.");
        }

        // Consomme le jeton courant et émet un successeur dans la même famille
        stored.setRevokedAt(now);
        refreshTokenRepository.save(stored);

        return issueTokenInFamily(utilisateur, stored.getFamilyId(), now);
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        String tokenHash = sha256Hex(rawRefreshToken);
        refreshTokenRepository.findByTokenHash(tokenHash)
                .ifPresent(stored -> refreshTokenRepository.revokeFamily(stored.getFamilyId(), OffsetDateTime.now()));
    }

    private AuthTokens issueNewFamily(Utilisateur utilisateur) {
        return issueTokenInFamily(utilisateur, UUID.randomUUID(), OffsetDateTime.now());
    }

    private AuthTokens issueTokenInFamily(Utilisateur utilisateur, UUID familyId, OffsetDateTime now) {
        String rawRefreshToken = generateOpaqueToken();
        RefreshToken entity = RefreshToken.builder()
                .utilisateur(utilisateur)
                .familyId(familyId)
                .tokenHash(sha256Hex(rawRefreshToken))
                .expiresAt(now.plusSeconds(jwtService.getRefreshExpirationSeconds()))
                .createdAt(now)
                .build();
        refreshTokenRepository.save(entity);

        String accessToken = jwtService.generateToken(utilisateur);
        AuthResponse response = new AuthResponse(
                accessToken,
                "Bearer",
                utilisateur.getId(),
                utilisateur.getNomComplet(),
                utilisateur.getRole()
        );
        return new AuthTokens(response, rawRefreshToken);
    }

    private static String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256Hex(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }
}
