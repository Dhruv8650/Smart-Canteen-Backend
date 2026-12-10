package com.smartcanteen.backend.security;

public class TokenRevocationUnavailableException extends RuntimeException {

    public TokenRevocationUnavailableException() {
        super("Authentication dependency unavailable");
    }
}
