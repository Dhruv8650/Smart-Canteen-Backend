package com.smartcanteen.backend.config;

import com.smartcanteen.backend.entity.Role;
import com.smartcanteen.backend.entity.User;
import com.smartcanteen.backend.repository.UserRepository;
import com.smartcanteen.backend.security.TokenRevocationUnavailableException;
import com.smartcanteen.backend.service.JwtService;
import com.smartcanteen.backend.service.TokenBlacklistService;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private static final String KITCHEN_ORDERS_TOPIC =
            "/topic/kitchen/orders";
    private static final String KITCHEN_SCHEDULE_TOPIC =
            "/topic/kitchen/schedule";
    private static final String ADMIN_ORDERS_TOPIC =
            "/topic/admin/orders";
    private static final String USER_ORDERS_TOPIC_PREFIX =
            "/topic/user/";
    private static final String CANTEEN_STATUS_TOPIC =
            "/topic/canteen/status";
    private static final String LEGACY_ORDERS_TOPIC =
            "/topic/orders";

    private static final Pattern USER_TOPIC_PATTERN =
            Pattern.compile("^/topic/user/([1-9][0-9]*)$");

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final TokenBlacklistService tokenBlacklistService;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
        restoreAuthentication(accessor);

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            authenticateConnect(accessor);
        } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
            authorizeSubscription(accessor);
        } else if (StompCommand.SEND.equals(accessor.getCommand())) {
            authorizeSend(accessor);
        }

        return MessageBuilder.createMessage(
                message.getPayload(),
                accessor.getMessageHeaders()
        );
    }

    private void restoreAuthentication(StompHeaderAccessor accessor) {
        Map<String, Object> sessionAttributes = accessor.getSessionAttributes();
        if (sessionAttributes == null) {
            return;
        }

        Object sessionUser = sessionAttributes.get("user");
        if (sessionUser instanceof Authentication authentication) {
            accessor.setUser(authentication);
        }
    }

    private void authenticateConnect(StompHeaderAccessor accessor) {
        String authHeader = accessor.getFirstNativeHeader("Authorization");
        if (authHeader == null) {
            authHeader = accessor.getFirstNativeHeader("authorization");
        }

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new BadCredentialsException(
                    "Missing or invalid Authorization header"
            );
        }

        String token = authHeader.substring(7).trim();
        if (token.isEmpty()) {
            throw new BadCredentialsException("Missing bearer token");
        }

        try {
            if (tokenBlacklistService.isBlacklisted(token)) {
                throw new BadCredentialsException("Invalid or expired token");
            }

            String email = jwtService.extractEmail(token);
            if (email == null || email.isBlank()) {
                throw new BadCredentialsException("Token subject is missing");
            }

            User user = userRepository.findByEmail(email)
                    .orElseThrow(() -> new BadCredentialsException(
                            "User not found"
                    ));

            validateUserIdentity(user);

            Authentication authentication =
                    new UsernamePasswordAuthenticationToken(
                            user,
                            null,
                            List.of(new SimpleGrantedAuthority(
                                    "ROLE_" + user.getRole().name()
                            ))
                    );
            accessor.setUser(authentication);

            Map<String, Object> sessionAttributes =
                    accessor.getSessionAttributes();
            if (sessionAttributes != null) {
                sessionAttributes.put("user", authentication);
            }
        } catch (TokenRevocationUnavailableException exception) {
            throw new AuthenticationCredentialsNotFoundException(
                    "Authentication service unavailable"
            );
        } catch (BadCredentialsException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BadCredentialsException(
                    "Invalid or expired token",
                    exception
            );
        }
    }

    private void authorizeSubscription(StompHeaderAccessor accessor) {
        Authentication authentication = requireAuthentication(accessor);
        User user = (User) authentication.getPrincipal();
        String destination = accessor.getDestination();

        if (destination == null || !destination.equals(destination.trim())) {
            throw new AccessDeniedException("Invalid subscription destination");
        }

        if (KITCHEN_ORDERS_TOPIC.equals(destination)
                || KITCHEN_SCHEDULE_TOPIC.equals(destination)) {
            requireRole(user, Role.KITCHEN);
            return;
        }

        if (ADMIN_ORDERS_TOPIC.equals(destination)) {
            requireRole(user, Role.ADMIN);
            return;
        }

        if (LEGACY_ORDERS_TOPIC.equals(destination)) {
            if (user.getRole() != Role.ADMIN
                    && user.getRole() != Role.MANAGER
                    && user.getRole() != Role.KITCHEN) {
                throw new AccessDeniedException("Access denied");
            }
            return;
        }

        if (CANTEEN_STATUS_TOPIC.equals(destination)) {
            return;
        }

        Matcher userTopic = USER_TOPIC_PATTERN.matcher(destination);
        if (userTopic.matches()) {
            long requestedUserId;
            try {
                requestedUserId = Long.parseLong(userTopic.group(1));
            } catch (NumberFormatException exception) {
                throw new AccessDeniedException("Invalid user destination");
            }

            if (!Long.valueOf(requestedUserId).equals(user.getId())) {
                throw new AccessDeniedException("Access denied");
            }
            return;
        }

        if (destination.startsWith(USER_ORDERS_TOPIC_PREFIX)) {
            throw new AccessDeniedException("Invalid user destination");
        }

        throw new AccessDeniedException("Unsupported subscription destination");
    }

    private void authorizeSend(StompHeaderAccessor accessor) {
        requireAuthentication(accessor);
        String destination = accessor.getDestination();
        if (destination == null
                || "/topic".equals(destination)
                || destination.startsWith("/topic/")) {
            throw new AccessDeniedException(
                    "Client publication to broker destinations is not allowed"
            );
        }
    }

    private Authentication requireAuthentication(
            StompHeaderAccessor accessor
    ) {
        Principal principal = accessor.getUser();
        if (!(principal instanceof Authentication authentication)
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof User user)) {
            throw new AuthenticationCredentialsNotFoundException(
                    "Unauthorized: no valid user in session"
            );
        }

        validateUserIdentity(user);
        return authentication;
    }

    private static void validateUserIdentity(User user) {
        if (user.getId() == null || user.getRole() == null
                || user.getEmail() == null || user.getEmail().isBlank()) {
            throw new AuthenticationCredentialsNotFoundException(
                    "Authenticated user identity is incomplete"
            );
        }
    }

    private static void requireRole(User user, Role requiredRole) {
        if (user.getRole() != requiredRole) {
            throw new AccessDeniedException("Access denied");
        }
    }
}
