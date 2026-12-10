package com.smartcanteen.backend.config;

import com.smartcanteen.backend.entity.Role;
import com.smartcanteen.backend.entity.User;
import com.smartcanteen.backend.repository.UserRepository;
import com.smartcanteen.backend.service.JwtService;
import com.smartcanteen.backend.service.TokenBlacklistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.smartcanteen.backend.security.TokenRevocationUnavailableException;

class WebSocketAuthInterceptorTest {

    private JwtService jwtService;
    private UserRepository users;
    private TokenBlacklistService tokenBlacklistService;
    private WebSocketAuthInterceptor interceptor;
    private MessageChannel channel;

    @BeforeEach
    void setUp() {
        jwtService = mock(JwtService.class);
        users = mock(UserRepository.class);
        tokenBlacklistService = mock(TokenBlacklistService.class);
        interceptor = new WebSocketAuthInterceptor(
                jwtService,
                users,
                tokenBlacklistService
        );
        channel = mock(MessageChannel.class);
    }

    @Test
    void validConnectAuthenticatesAndStoresUserInSession() {
        User user = user(7L, Role.KITCHEN);
        when(jwtService.extractEmail("token")).thenReturn(user.getEmail());
        when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));

        Map<String, Object> session = new HashMap<>();
        Message<?> connect = connectMessage("token", session);

        assertDoesNotThrow(() -> interceptor.preSend(connect, channel));

        Authentication authentication =
                assertInstanceOf(Authentication.class, session.get("user"));
        assertEqualsUser(user, authentication);
    }

    @Test
    void inactiveUserUsesExistingHttpAuthenticationPolicy() {
        User user = user(7L, Role.USER);
        user.setActive(false);
        when(jwtService.extractEmail("inactive-token"))
                .thenReturn(user.getEmail());
        when(users.findByEmail(user.getEmail()))
                .thenReturn(Optional.of(user));

        assertDoesNotThrow(() -> interceptor.preSend(
                connectMessage("inactive-token", new HashMap<>()),
                channel
        ));
    }
    @Test
    void missingConnectAuthenticationIsRejected() {
        assertThrows(
                BadCredentialsException.class,
                () -> interceptor.preSend(
                        connectMessage(null, new HashMap<>()),
                        channel
                )
        );
    }

    @Test
    void invalidConnectTokenIsRejected() {
        when(jwtService.extractEmail("expired"))
                .thenThrow(new IllegalArgumentException("expired"));

        assertThrows(
                BadCredentialsException.class,
                () -> interceptor.preSend(
                        connectMessage("expired", new HashMap<>()),
                        channel
                )
        );
    }

    @Test
    void revokedConnectTokenIsRejected() {
        when(tokenBlacklistService.isBlacklisted("revoked")).thenReturn(true);

        assertThrows(
                BadCredentialsException.class,
                () -> interceptor.preSend(
                        connectMessage("revoked", new HashMap<>()),
                        channel
                )
        );
    }

    @Test
    void unavailableRevocationStoreDoesNotAuthenticateConnection() {
        when(tokenBlacklistService.isBlacklisted("unavailable"))
                .thenThrow(new TokenRevocationUnavailableException());

        assertThrows(
                AuthenticationCredentialsNotFoundException.class,
                () -> interceptor.preSend(
                        connectMessage("unavailable", new HashMap<>()),
                        channel
                )
        );
    }

    @Test
    void missingSubscriptionAuthenticationIsRejected() {
        assertThrows(
                AuthenticationCredentialsNotFoundException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/kitchen/orders",
                                null),
                        channel
                )
        );
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"USER", "ADMIN", "MANAGER"})
    void onlyKitchenRoleCanSubscribeToKitchenTopics(Role role) {
        User user = user(7L, role);

        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/kitchen/orders",
                                authenticated(user)),
                        channel
                )
        );
        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/kitchen/schedule",
                                authenticated(user)),
                        channel
        ));
    }

    @Test
    void kitchenRoleCanSubscribeToBothKitchenTopics() {
        User user = user(7L, Role.KITCHEN);

        assertDoesNotThrow(() -> interceptor.preSend(
                message(StompCommand.SUBSCRIBE,
                        "/topic/kitchen/orders",
                        authenticated(user)),
                channel
        ));
        assertDoesNotThrow(() -> interceptor.preSend(
                message(StompCommand.SUBSCRIBE,
                        "/topic/kitchen/schedule",
                        authenticated(user)),
                channel
        ));
    }

    @Test
    void administratorTopicRequiresAdministratorRole() {
        assertDoesNotThrow(() -> interceptor.preSend(
                message(StompCommand.SUBSCRIBE,
                        "/topic/admin/orders",
                        authenticated(user(7L, Role.ADMIN))),
                channel
        ));
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"USER", "MANAGER", "KITCHEN"})
    void nonAdministratorCannotSubscribeToAdministratorTopic(Role role) {
        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/admin/orders",
                                authenticated(user(7L, role))),
                        channel
                )
        );
    }

    @Test
    void authenticatedUserCanSubscribeOnlyToOwnTopic() {
        User user = user(7L, Role.USER);

        assertDoesNotThrow(() -> interceptor.preSend(
                message(StompCommand.SUBSCRIBE,
                        "/topic/user/7",
                        authenticated(user)),
                channel
        ));

        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/user/8",
                                authenticated(user)),
                        channel
        ));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/topic/user",
            "/topic/user/",
            "/topic/user/0",
            "/topic/user/7/extra",
            "/topic/user/{id}",
            "/topic/user/*",
            "/topic/user/**",
            "/topic/user/7*"
    })
    void malformedOrAmbiguousUserTopicsAreRejected(String destination) {
        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                destination,
                                authenticated(user(7L, Role.USER))),
                        channel
                )
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/topic/kitchen/*",
            "/topic/kitchen/**",
            "/topic/kitchen/?",
            "/topic/kitchen/orders/",
            "/topic/admin/orders/**",
            "/topic/user/7/**",
            "/topic/unknown"
    })
    void unsupportedDestinationPatternsAreRejected(String destination) {
        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                destination,
                                authenticated(user(7L, Role.KITCHEN))),
                        channel
                )
        );
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"ADMIN", "MANAGER", "KITCHEN"})
    void legacyOrdersTopicKeepsExistingRolePolicy(Role role) {
        assertDoesNotThrow(() -> interceptor.preSend(
                message(StompCommand.SUBSCRIBE,
                        "/topic/orders",
                        authenticated(user(7L, role))),
                channel
        ));
    }

    @Test
    void ordinaryUserCannotSubscribeToLegacyOrdersTopic() {
        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/orders",
                                authenticated(user(7L, Role.USER))),
                        channel
                )
        );
    }

    @Test
    void canteenStatusRemainsAvailableToAuthenticatedUsers() {
        assertDoesNotThrow(() -> interceptor.preSend(
                message(StompCommand.SUBSCRIBE,
                        "/topic/canteen/status",
                        authenticated(user(7L, Role.USER))),
                channel
        ));
    }

    @Test
    void invalidAuthenticationPrincipalIsRejected() {
        Authentication authentication =
                new UsernamePasswordAuthenticationToken(
                        "user@example.test",
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_USER"))
                );

        assertThrows(
                AuthenticationCredentialsNotFoundException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SUBSCRIBE,
                                "/topic/user/7",
                                authentication),
                        channel
                )
        );
    }

    @Test
    void directClientSendToBrokerDestinationIsRejected() {
        assertThrows(
                AccessDeniedException.class,
                () -> interceptor.preSend(
                        message(StompCommand.SEND,
                                "/topic/kitchen/orders",
                                authenticated(user(7L, Role.KITCHEN))),
                        channel
                )
        );
    }

    @Test
    void authenticatedApplicationSendRemainsCompatible() {
        Message<?> message = message(
                StompCommand.SEND,
                "/app/orders",
                authenticated(user(7L, Role.USER))
        );

        assertNotNull(interceptor.preSend(message, channel));
    }

    @Test
    void protocolLifecycleMessagesRemainUnchanged() {
        Message<?> message = message(
                StompCommand.DISCONNECT,
                null,
                null
        );

        assertNotNull(interceptor.preSend(message, channel));
    }

    private Message<?> connectMessage(
            String token,
            Map<String, Object> sessionAttributes
    ) {
        StompHeaderAccessor accessor =
                StompHeaderAccessor.create(StompCommand.CONNECT);
        if (token != null) {
            accessor.setNativeHeader("Authorization", "Bearer " + token);
        }
        accessor.setSessionAttributes(sessionAttributes);
        return MessageBuilder.createMessage(
                new byte[0],
                accessor.getMessageHeaders()
        );
    }

    private Message<?> message(
            StompCommand command,
            String destination,
            Authentication authentication
    ) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (authentication != null) {
            accessor.setUser(authentication);
        }
        return MessageBuilder.createMessage(
                new byte[0],
                accessor.getMessageHeaders()
        );
    }

    private static Authentication authenticated(User user) {
        return new UsernamePasswordAuthenticationToken(
                user,
                null,
                List.of(new SimpleGrantedAuthority(
                        "ROLE_" + user.getRole().name()
                ))
        );
    }

    private static User user(Long id, Role role) {
        return User.builder()
                .id(id)
                .email("user-" + id + "@example.test")
                .name("WebSocket user")
                .role(role)
                .active(true)
                .build();
    }

    private static void assertEqualsUser(
            User expected,
            Authentication authentication
    ) {
        assertEquals(expected, authentication.getPrincipal());
        assertEquals(true, authentication.isAuthenticated());
    }
}
