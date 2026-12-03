package ma.skaii.oliv.config;

import lombok.RequiredArgsConstructor;
import ma.skaii.oliv.security.CustomUserDetailsService;
import ma.skaii.oliv.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.NonNull;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final JwtService jwtService;
    private final CustomUserDetailsService userDetailsService;

    @Value("${oliv.cors.allowed-origins:http://localhost:5173,http://localhost:3000}")
    private String allowedOriginsRaw;

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // Canal de diffusion serveur -> clients (Expéditeur, Destinataire, Dispatch)
        registry.enableSimpleBroker("/topic");
        // Préfixe pour les messages envoyés par les clients vers le serveur
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] origins = Arrays.stream(allowedOriginsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !"*".equals(s))
                .toArray(String[]::new);

        // WebSocket natif compatible @stomp/stompjs v7 (brokerURL: ws://.../ws)
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(origins);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompAuthInterceptor());
    }

    public ChannelInterceptor stompAuthInterceptor() {
        return new ChannelInterceptor() {
            @Override
            public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null) {
                    return message;
                }

                // 1. CONNECT : authentifie le JWT si présent, mais autorise les connexions anonymes (suivi public destinataire)
                if (StompCommand.CONNECT.equals(accessor.getCommand())) {
                    String authHeader = accessor.getFirstNativeHeader("Authorization");
                    if (authHeader != null && authHeader.startsWith("Bearer ")) {
                        String jwt = authHeader.substring(7);
                        try {
                            String username = jwtService.extractUsername(jwt);
                            UserDetails userDetails = userDetailsService.loadUserByUsername(username);
                            if (jwtService.isTokenValid(jwt, userDetails)
                                    && userDetails.isEnabled()
                                    && userDetails.isAccountNonLocked()) {
                                UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                                        userDetails,
                                        null,
                                        userDetails.getAuthorities()
                                );
                                accessor.setUser(auth);
                            }
                        } catch (Exception ignored) {
                            // Jeton invalide ou expiré : session non authentifiée, contrôlée au moment du SUBSCRIBE
                        }
                    }
                    return message;
                }

                // 2. SUBSCRIBE : contrôle d'accès par préfixe de topic
                if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                    String destination = accessor.getDestination();
                    if (destination == null || destination.isBlank()) {
                        throw new MessagingException("Destination STOMP manquante.");
                    }

                    // Suivi destinataire sans compte : protégé par un token UUID aléatoire non devinable
                    if (destination.startsWith("/topic/suivi/")) {
                        String trackingToken = destination.substring("/topic/suivi/".length());
                        if (trackingToken.isBlank() || trackingToken.contains("*")) {
                            throw new MessagingException("Token de suivi invalide.");
                        }
                        return message;
                    }

                    if (!(accessor.getUser() instanceof Authentication auth) || !auth.isAuthenticated()) {
                        throw new MessagingException("Unauthorized");
                    }

                    Set<String> roles = auth.getAuthorities().stream()
                            .map(GrantedAuthority::getAuthority)
                            .collect(Collectors.toSet());

                    if (destination.startsWith("/topic/dispatch/")) {
                        if (!roles.contains("ROLE_OPERATEUR_DISPATCH") && !roles.contains("ROLE_ADMIN")) {
                            throw new MessagingException("Forbidden");
                        }
                    }
                }

                return message;
            }
        };
    }
}
