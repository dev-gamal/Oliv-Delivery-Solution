package ma.skaii.oliv.config;

import ma.skaii.oliv.domain.entity.Utilisateur;
import ma.skaii.oliv.domain.enums.RoleUtilisateur;
import ma.skaii.oliv.domain.enums.StatutCompte;
import ma.skaii.oliv.security.CustomUserDetails;
import ma.skaii.oliv.security.CustomUserDetailsService;
import ma.skaii.oliv.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class WebSocketAuthInterceptorTest {

    @Mock
    private JwtService jwtService;
    @Mock
    private CustomUserDetailsService userDetailsService;

    private ChannelInterceptor interceptor;
    private MessageChannel channel;

    @BeforeEach
    void setUp() {
        WebSocketConfig config = new WebSocketConfig(jwtService, userDetailsService);
        interceptor = config.stompAuthInterceptor();
        channel = mock(MessageChannel.class);
    }

    @Test
    @DisplayName("Anonymous CONNECT and SUBSCRIBE to /topic/suivi/{token} are allowed")
    void anonymousSuiviTracking_Allowed() {
        StompHeaderAccessor connectAcc = StompHeaderAccessor.create(StompCommand.CONNECT);
        connectAcc.setLeaveMutable(true);
        Message<?> connectMsg = MessageBuilder.createMessage(new byte[0], connectAcc.getMessageHeaders());
        assertThat(interceptor.preSend(connectMsg, channel)).isNotNull();

        StompHeaderAccessor subAcc = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        subAcc.setDestination("/topic/suivi/" + UUID.randomUUID());
        subAcc.setLeaveMutable(true);
        Message<?> subMsg = MessageBuilder.createMessage(new byte[0], subAcc.getMessageHeaders());
        assertThat(interceptor.preSend(subMsg, channel)).isNotNull();
    }

    @Test
    @DisplayName("Anonymous SUBSCRIBE to /topic/dispatch/** is rejected")
    void anonymousDispatchSubscribe_Rejected() {
        StompHeaderAccessor subAcc = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        subAcc.setDestination("/topic/dispatch/zone/ZONE_PILOTE_MAROC");
        subAcc.setLeaveMutable(true);
        Message<?> subMsg = MessageBuilder.createMessage(new byte[0], subAcc.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(subMsg, channel))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining("Unauthorized");
    }

    @Test
    @DisplayName("LIVREUR cannot subscribe to /topic/dispatch/**, OPERATEUR_DISPATCH can")
    void dispatchSubscribe_EnforcesRole() {
        CustomUserDetails livreur = new CustomUserDetails(Utilisateur.builder()
                .id(UUID.randomUUID())
                .nomComplet("Livreur")
                .telephone("0611111111")
                .motDePasseHash("hash")
                .role(RoleUtilisateur.LIVREUR)
                .statut(StatutCompte.ACTIF)
                .build());

        StompHeaderAccessor livreurAcc = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        livreurAcc.setDestination("/topic/dispatch/zone/ZONE_PILOTE_MAROC");
        livreurAcc.setUser(new UsernamePasswordAuthenticationToken(livreur, null, livreur.getAuthorities()));
        livreurAcc.setLeaveMutable(true);
        Message<?> livreurMsg = MessageBuilder.createMessage(new byte[0], livreurAcc.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(livreurMsg, channel))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining("Forbidden");

        CustomUserDetails dispatcher = new CustomUserDetails(Utilisateur.builder()
                .id(UUID.randomUUID())
                .nomComplet("Dispatch")
                .telephone("0622222222")
                .motDePasseHash("hash")
                .role(RoleUtilisateur.OPERATEUR_DISPATCH)
                .statut(StatutCompte.ACTIF)
                .build());

        StompHeaderAccessor dispatchAcc = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        dispatchAcc.setDestination("/topic/dispatch/zone/ZONE_PILOTE_MAROC");
        dispatchAcc.setUser(new UsernamePasswordAuthenticationToken(dispatcher, null, dispatcher.getAuthorities()));
        dispatchAcc.setLeaveMutable(true);
        Message<?> dispatchMsg = MessageBuilder.createMessage(new byte[0], dispatchAcc.getMessageHeaders());

        assertThat(interceptor.preSend(dispatchMsg, channel)).isNotNull();
    }
}
