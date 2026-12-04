package com.smartcanteen.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcanteen.backend.dto.response.scheduling.*;
import com.smartcanteen.backend.entity.*;
import com.smartcanteen.backend.exception.GlobalExceptionHandler;
import com.smartcanteen.backend.repository.KitchenTaskExecutionRepository;
import com.smartcanteen.backend.repository.OrderRepository;
import com.smartcanteen.backend.security.*;
import com.smartcanteen.backend.service.CanteenService;
import com.smartcanteen.backend.service.OrderService;
import com.smartcanteen.backend.service.JwtService;
import com.smartcanteen.backend.service.ScannerSessionService;
import com.smartcanteen.backend.service.TokenBlacklistService;
import com.smartcanteen.backend.service.scheduling.TaskExecutionService;
import com.smartcanteen.backend.service.scheduling.impl.KitchenTaskDecompositionServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static com.smartcanteen.backend.entity.KitchenResourceType.GRILL;
import static com.smartcanteen.backend.entity.TaskExecutionStatus.*;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(
        controllers = KitchenController.class,
        properties = {
                "jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
                "spring.security.oauth2.client.registration.google.client-id=test-client",
                "spring.security.oauth2.client.registration.google.client-secret=test-secret"
        }
)
@ContextConfiguration(classes = {
        KitchenController.class,
        SecurityConfig.class,
        GlobalExceptionHandler.class,
        CustomAuthenticationEntryPoint.class,
        CustomAccessDeniedHandler.class,
        JwtAuthenticationFilter.class,
        ScannerSessionFilter.class,
        JwtService.class,
        KitchenTaskExecutionApiTest.ExecutionConfiguration.class
})
class KitchenTaskExecutionApiTest {

    private static final String EXECUTIONS =
            "/kitchen/orders/1/items/2/executions";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private TaskExecutionService service;

    @Autowired
    private JwtService jwtService;

    @MockBean
    private OrderService orders;

    @MockBean
    private CanteenService canteenService;

    @MockBean
    private OrderRepository orderRepository;

    @MockBean
    private KitchenTaskExecutionRepository executionRepository;

    @MockBean
    private CustomUserDetailsService userDetailsService;

    @MockBean
    private TokenBlacklistService tokenBlacklistService;

    @MockBean
    private ScannerSessionService scannerSessionService;

    @MockBean
    private OAuth2SuccessHandler oauthSuccessHandler;

    @MockBean
    private OAuth2FailureHandler oauthFailureHandler;

    private Order order;

    private OrderItem item;


    @Configuration(proxyBeanMethods = false)
    static class ExecutionConfiguration {

        @Bean
        TaskExecutionService taskExecutionService(
                OrderRepository orders,
                KitchenTaskExecutionRepository executions
        ) {

            return new TaskExecutionService(
                    orders,
                    executions,
                    new KitchenTaskDecompositionServiceImpl(),
                    true
            );
        }


        @Bean
        ClientRegistrationRepository clientRegistrations() {

            // Test-only OAuth2 registration.
            // No external provider discovery or network calls.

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

            return new InMemoryClientRegistrationRepository(
                    registration
            );
        }
    }


    @BeforeEach
    void setUp() {

        ReflectionTestUtils.setField(
                service,
                "enabled",
                true
        );

        FoodItem food = new FoodItem();

        ReflectionTestUtils.setField(food, "id", 3L);

        food.setItemType(ItemType.COOKED);
        food.setRequiredResource(GRILL);
        food.setPrepTimeMinutes(5);

        item = new OrderItem();

        ReflectionTestUtils.setField(item, "id", 2L);

        item.setFoodItem(food);
        item.setQuantity(2);

        order = new Order();

        ReflectionTestUtils.setField(order, "id", 1L);

        order.setStatus(OrderStatus.PREPARING);
        order.setOrderItems(List.of(item));

        item.setOrder(order);

        when(orderRepository.findByIdForUpdate(1L))
                .thenReturn(Optional.of(order));
    }


    @Test
    void filtersEnforceAuthenticationAndKitchenRole()
            throws Exception {

        mvc.perform(post(EXECUTIONS))

                .andExpect(status().isUnauthorized());

        mvc.perform(get("/kitchen/schedule"))

                .andExpect(status().isUnauthorized());


        for (String role : List.of(
                "USER",
                "ADMIN",
                "MANAGER"
        )) {

            mvc.perform(
                            post(EXECUTIONS)
                                    .with(bearer(role))
                    )

                    .andExpect(status().isForbidden());


            mvc.perform(
                            post(EXECUTIONS + "/8/start")
                                    .with(bearer(role))
                    )

                    .andExpect(status().isForbidden());


            mvc.perform(
                            get("/kitchen/schedule")
                                    .with(bearer(role))
                    )

                    .andExpect(status().isForbidden());
        }

        verifyNoInteractions(
                orderRepository,
                executionRepository
        );
    }


    @Test
    void rejectsMalformedAndBlacklistedJwtBeforeAccessingExecutionService()
            throws Exception {

        mvc.perform(
                        post(EXECUTIONS)

                                .header(
                                        "Authorization",
                                        "Bearer invalid.jwt.token"
                                )
                )

                .andExpect(status().isUnauthorized());


        String blocked =
                jwtService.generateToken("blocked@example.test");

        when(tokenBlacklistService.isBlacklisted(blocked))
                .thenReturn(true);


        mvc.perform(
                        post(EXECUTIONS)

                                .header(
                                        "Authorization",
                                        "Bearer " + blocked
                                )
                )

                .andExpect(status().isUnauthorized());


        verifyNoInteractions(
                orderRepository,
                executionRepository
        );
    }


    @Test
    void disabledEndpointsReturn404AndScheduleHasNoExecutionProperty()
            throws Exception {

        ReflectionTestUtils.setField(
                service,
                "enabled",
                false
        );

        when(orders.getKitchenScheduleSnapshot())
                .thenReturn(snapshot());


        mvc.perform(
                        post(EXECUTIONS)
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isNotFound());


        mvc.perform(
                        post(EXECUTIONS + "/8/complete")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isNotFound());


        mvc.perform(
                        get("/kitchen/schedule")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isOk())

                .andExpect(
                        jsonPath(
                                "$.data.resources[0].dispatchQueue[0].execution"
                        ).doesNotHaveJsonPath()
                );


        verifyNoInteractions(
                orderRepository,
                executionRepository
        );
    }


    @Test
    void dispatchReturnsCreatedThenOkOnReplay()
            throws Exception {

        when(executionRepository.save(
                any(KitchenTaskExecution.class)
        )).thenAnswer(invocation -> {

            KitchenTaskExecution execution =
                    invocation.getArgument(0);

            ReflectionTestUtils.setField(
                    execution,
                    "id",
                    8L
            );

            return execution;
        });


        when(executionRepository
                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(2L))

                .thenReturn(
                        Optional.empty(),
                        Optional.of(execution())
                );


        mvc.perform(
                        post(EXECUTIONS)
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isCreated())

                .andExpect(
                        jsonPath("$.data.id").value(8)
                )

                .andExpect(
                        jsonPath("$.data.resource").value("GRILL")
                )

                .andExpect(
                        jsonPath("$.data.predictedDurationSeconds")
                                .value(600)
                );


        mvc.perform(
                        post(EXECUTIONS)
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isOk())

                .andExpect(
                        jsonPath("$.data.id").value(8)
                );


        verify(executionRepository)
                .save(any(KitchenTaskExecution.class));
    }


    @Test
    void returnsActionResultsAndConflicts()
            throws Exception {

        KitchenTaskExecution execution = execution();


        when(executionRepository
                .findByIdAndOrderItem_Id(8L, 2L))

                .thenReturn(Optional.of(execution));


        when(executionRepository
                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(2L))

                .thenReturn(Optional.of(execution));


        // Cannot complete before starting.

        mvc.perform(
                        post(EXECUTIONS + "/8/complete")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isConflict());


        // Start execution.

        mvc.perform(
                        post(EXECUTIONS + "/8/start")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isOk())

                .andExpect(
                        jsonPath("$.data.status")
                                .value(IN_PROGRESS.name())
                );


        // Complete execution.

        mvc.perform(
                        post(EXECUTIONS + "/8/complete")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isOk())

                .andExpect(
                        jsonPath("$.data.status")
                                .value(COMPLETED.name())
                )

                .andExpect(
                        jsonPath("$.data.actualDurationSeconds")
                                .isNumber()
                );


        // Abandon another open execution.

        KitchenTaskExecution open = execution();


        when(executionRepository
                .findByIdAndOrderItem_Id(8L, 2L))

                .thenReturn(Optional.of(open));


        when(executionRepository
                .findFirstByOrderItem_IdOrderByScheduleGenerationDesc(2L))

                .thenReturn(Optional.of(open));


        mvc.perform(
                        post(EXECUTIONS + "/8/abandon")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isOk())

                .andExpect(
                        jsonPath("$.data.status")
                                .value(ABANDONED.name())
                )

                .andExpect(
                        jsonPath("$.data.abandonedAt")
                                .isString()
                )

                .andExpect(
                        jsonPath("$.data.actualDurationSeconds")
                                .doesNotExist()
                );
    }


    @Test
    void rejectsMalformedIdsAndMismatchedMembership()
            throws Exception {

        mvc.perform(
                        post(EXECUTIONS)

                                .param(
                                        "previousExecutionId",
                                        "nope"
                                )

                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isBadRequest());


        mvc.perform(
                        post(
                                "/kitchen/orders/1/items/99/executions"
                        )

                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isNotFound());


        mvc.perform(
                        post(EXECUTIONS + "/99/start")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isNotFound());
    }


    @Test
    void enrichesOnlyTheHttpSnapshotAndUsesOneBatchRead()
            throws Exception {

        KitchenScheduleSnapshotResponseDTO baseline =
                snapshot();


        assertFalse(
                json.writeValueAsString(baseline)
                        .contains("\"execution\"")
        );


        when(orders.getKitchenScheduleSnapshot())

                .thenReturn(
                        snapshot(),
                        baseline
                );


        when(executionRepository.findLatestForItems(
                List.of(2L, 4L)
        )).thenReturn(List.of(execution()));


        mvc.perform(
                        get("/kitchen/schedule")
                                .with(bearer("KITCHEN"))
                )

                .andExpect(status().isOk())

                .andExpect(
                        jsonPath(
                                "$.data.resources[0].dispatchQueue[0].execution.id"
                        ).value(8)
                )

                .andExpect(
                        jsonPath(
                                "$.data.resources[0].dispatchQueue[0].execution.status"
                        ).value("DISPATCHED")
                )

                .andExpect(
                        jsonPath(
                                "$.data.resources[0].dispatchQueue[0].execution.resource"
                        ).value("GRILL")
                )

                .andExpect(
                        jsonPath(
                                "$.data.resources[0].dispatchQueue[1].execution"
                        ).doesNotHaveJsonPath()
                );


        assertFalse(
                json.writeValueAsString(
                        orders.getKitchenScheduleSnapshot()
                ).contains("\"execution\"")
        );


        verify(executionRepository)
                .findLatestForItems(List.of(2L, 4L));

        verifyNoMoreInteractions(executionRepository);

        verifyNoInteractions(orderRepository);
    }


    private RequestPostProcessor bearer(String role) {

        String email =
                role.toLowerCase(java.util.Locale.ROOT)
                        + "@example.test";


        when(userDetailsService.loadUserByUsername(email))

                .thenReturn(
                        org.springframework.security.core.userdetails.User

                                .withUsername(email)

                                .password("unused-test-password")

                                .roles(role)

                                .build()
                );


        String token = jwtService.generateToken(email);


        return request -> {

            request.addHeader(
                    "Authorization",
                    "Bearer " + token
            );

            return request;
        };
    }


    private KitchenTaskExecution execution() {

        KitchenTaskExecution execution =
                new KitchenTaskExecution(

                        item,

                        GRILL,

                        1,

                        600,

                        LocalDateTime.now(ZoneOffset.UTC)
                                .minusSeconds(1)
                );


        ReflectionTestUtils.setField(
                execution,
                "id",
                8L
        );

        return execution;
    }


    private static KitchenScheduleSnapshotResponseDTO snapshot() {

        LocalDateTime now =
                LocalDateTime.now(ZoneOffset.UTC);


        var resource =
                new KitchenResourceScheduleResponseDTO(

                        GRILL,

                        15,

                        0.5,

                        0.5,

                        now,

                        15,

                        List.of(
                                new KitchenDispatchTaskResponseDTO(
                                        1L,
                                        2L,
                                        3L,
                                        10,
                                        1
                                ),

                                new KitchenDispatchTaskResponseDTO(
                                        1L,
                                        4L,
                                        5L,
                                        5,
                                        2
                                )
                        ),

                        List.of()
                );


        return new KitchenScheduleSnapshotResponseDTO(

                now,

                1,

                2,

                null,

                List.of(resource),

                List.of()
        );
    }
}