package com.smartcanteen.backend.controller;

import com.smartcanteen.backend.security.CustomAccessDeniedHandler;
import com.smartcanteen.backend.security.CustomAuthenticationEntryPoint;
import com.smartcanteen.backend.security.JwtAuthenticationFilter;
import com.smartcanteen.backend.security.OAuth2FailureHandler;
import com.smartcanteen.backend.security.OAuth2SuccessHandler;
import com.smartcanteen.backend.security.ScannerSessionFilter;
import com.smartcanteen.backend.security.CustomUserDetailsService;
import com.smartcanteen.backend.service.JwtService;
import com.smartcanteen.backend.service.ScannerSessionService;
import com.smartcanteen.backend.service.TokenBlacklistService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
        value = WebSocketTestController.class,
        properties = {
                "jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                "spring.security.oauth2.client.registration.google.client-id=test-client",
                "spring.security.oauth2.client.registration.google.client-secret=test-secret"
        }
)
@Import({
        com.smartcanteen.backend.security.SecurityConfig.class,
        CustomAuthenticationEntryPoint.class,
        CustomAccessDeniedHandler.class,
        JwtAuthenticationFilter.class,
        ScannerSessionFilter.class,
        WebSocketTestController.class,
        WebSocketTestControllerSecurityTest.OAuthConfiguration.class
})
@ActiveProfiles("dev")
class WebSocketTestControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SimpMessagingTemplate messagingTemplate;

    @MockBean
    private JwtService jwtService;

    @MockBean
    private CustomUserDetailsService userDetailsService;

    @MockBean
    private TokenBlacklistService tokenBlacklistService;

    @MockBean
    private ScannerSessionService scannerSessionService;

    @MockBean
    private OAuth2SuccessHandler oauth2SuccessHandler;

    @MockBean
    private OAuth2FailureHandler oauth2FailureHandler;

    @Test
    @WithMockUser(username = "test-user")
    void fabricatedMessageEndpointIsDeniedEvenInDevelopmentProfile()
            throws Exception {
        mockMvc.perform(get("/test/ws"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(messagingTemplate);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OAuthConfiguration {

        @Bean
        ClientRegistrationRepository clientRegistrations() {
            ClientRegistration registration =
                    ClientRegistration.withRegistrationId("test")
                            .clientId("test-client")
                            .clientSecret("test-secret")
                            .authorizationGrantType(
                                    AuthorizationGrantType.AUTHORIZATION_CODE
                            )
                            .redirectUri(
                                    "{baseUrl}/login/oauth2/code/{registrationId}"
                            )
                            .scope("profile")
                            .authorizationUri(
                                    "https://example.test/oauth/authorize"
                            )
                            .tokenUri(
                                    "https://example.test/oauth/token"
                            )
                            .userInfoUri(
                                    "https://example.test/oauth/userinfo"
                            )
                            .userNameAttributeName("sub")
                            .clientName("Test OAuth2")
                            .build();

            return new InMemoryClientRegistrationRepository(registration);
        }
    }
}
