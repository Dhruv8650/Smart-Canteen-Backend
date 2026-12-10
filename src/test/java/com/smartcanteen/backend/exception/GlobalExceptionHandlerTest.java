package com.smartcanteen.backend.exception;

import com.smartcanteen.backend.dto.common.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GlobalExceptionHandlerTest {

    @Test
    void fallbackDoesNotExposeInternalExceptionMessage() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/protected");

        ResponseEntity<ErrorResponse> response =
                new GlobalExceptionHandler().handleAll(
                        new RuntimeException("secret diagnostic"),
                        request
                );

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("Internal server error", response.getBody().getMessage());
    }

    @Test
    void tokenDependencyFailureUsesGenericServiceUnavailableResponse() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/users/refresh");

        ResponseEntity<ErrorResponse> response =
                new GlobalExceptionHandler().handleTokenRevocationUnavailable(
                        new com.smartcanteen.backend.security.TokenRevocationUnavailableException(),
                        request
                );

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals(
                "Authentication dependency unavailable",
                response.getBody().getMessage()
        );
    }
}
