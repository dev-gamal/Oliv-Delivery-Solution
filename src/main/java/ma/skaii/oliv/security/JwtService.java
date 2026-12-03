package ma.skaii.oliv.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import ma.skaii.oliv.domain.entity.Utilisateur;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Date;
import java.util.Map;
import java.util.function.Function;

@Service
public class JwtService {

    public static final String CLAIM_TOKEN_TYPE = "tokenType";
    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_REFRESH = "refresh";

    @Value("${oliv.security.jwt.secret}")
    private String secretKeyHex;

    @Value("${oliv.security.jwt.expiration-ms:900000}")
    private long jwtExpirationMs;

    @Value("${oliv.security.jwt.refresh-expiration-ms:604800000}")
    private long refreshExpirationMs;

    public String generateToken(Utilisateur utilisateur) {
        return buildToken(utilisateur, jwtExpirationMs, TOKEN_TYPE_ACCESS);
    }

    public String generateRefreshToken(Utilisateur utilisateur) {
        return buildToken(utilisateur, refreshExpirationMs, TOKEN_TYPE_REFRESH);
    }

    public long getRefreshExpirationSeconds() {
        return Math.max(60L, refreshExpirationMs / 1000L);
    }

    private String buildToken(Utilisateur utilisateur, long ttlMs, String tokenType) {
        Map<String, Object> extraClaims = Map.of(
                "userId", utilisateur.getId().toString(),
                "role", utilisateur.getRole().name(),
                CLAIM_TOKEN_TYPE, tokenType
        );

        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + ttlMs);

        return Jwts.builder()
                .claims(extraClaims)
                .subject(utilisateur.getTelephone())
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(getSigningKey())
                .compact();
    }

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    public String extractTokenType(String token) {
        return extractClaim(token, claims -> claims.get(CLAIM_TOKEN_TYPE, String.class));
    }

    public boolean isTokenValid(String token, UserDetails userDetails) {
        final String username = extractUsername(token);
        final String tokenType = extractTokenType(token);
        boolean isAccess = tokenType == null || TOKEN_TYPE_ACCESS.equals(tokenType);
        return isAccess && username.equals(userDetails.getUsername()) && !isTokenExpired(token);
    }

    public boolean isRefreshTokenValid(String token, UserDetails userDetails) {
        final String username = extractUsername(token);
        final String tokenType = extractTokenType(token);
        return TOKEN_TYPE_REFRESH.equals(tokenType)
                && username.equals(userDetails.getUsername())
                && !isTokenExpired(token);
    }

    private boolean isTokenExpired(String token) {
        return extractClaim(token, Claims::getExpiration).before(new Date());
    }

    private <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
        return claimsResolver.apply(claims);
    }

    private SecretKey getSigningKey() {
        byte[] keyBytes = Decoders.BASE64.decode(secretKeyHex);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
