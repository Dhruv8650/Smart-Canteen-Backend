package com.smartcanteen.backend.service.impl;

import com.smartcanteen.backend.security.TokenRevocationUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TokenBlacklistServiceImplTest {

    private RedisTemplate<String, Object> redisTemplate;
    private ValueOperations<String, Object> valueOperations;
    private TokenBlacklistServiceImpl service;

    @BeforeEach
    void setUp() {
        redisTemplate = mock(RedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        service = new TokenBlacklistServiceImpl(redisTemplate);
    }

    @Test
    void redisFailureDuringBlacklistCheckFailsClosed() {
        when(redisTemplate.hasKey(anyString()))
                .thenThrow(new IllegalStateException("Redis unavailable"));

        assertThrows(
                TokenRevocationUnavailableException.class,
                () -> service.isBlacklisted("token")
        );
    }

    @Test
    void redisFalseResultMeansTokenIsNotBlacklisted() {
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        assertFalse(service.isBlacklisted("token"));
    }

    @Test
    void redisFailureDuringRefreshValidationFailsClosed() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString()))
                .thenThrow(new IllegalStateException("Redis unavailable"));

        assertThrows(
                TokenRevocationUnavailableException.class,
                () -> service.isValidRefreshToken("user@example.test", "token")
        );
    }
}
