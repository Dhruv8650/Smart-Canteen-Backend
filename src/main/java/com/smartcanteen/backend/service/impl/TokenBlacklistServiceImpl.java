package com.smartcanteen.backend.service.impl;

import com.smartcanteen.backend.security.TokenRevocationUnavailableException;
import com.smartcanteen.backend.service.TokenBlacklistService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class TokenBlacklistServiceImpl  implements TokenBlacklistService {

    private final RedisTemplate<String,Object> redisTemplate;
    private static final String BLACKLIST_PREFIX = "blacklist:";
    private static final String REFRESH_PREFIX = "refresh:";

    @Override
    public void blacklistToken(String token) {
        try{
            redisTemplate.opsForValue().set(
                    BLACKLIST_PREFIX+token,
                    "true",
                    1, TimeUnit.DAYS // token expiry time
            );
        } catch (Exception exception) {
            log.error("Redis token revocation operation unavailable");
            throw new TokenRevocationUnavailableException();
        }
    }


    @Override
    public boolean isBlacklisted(String token) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(BLACKLIST_PREFIX + token));
        } catch (Exception exception) {
            log.error("Redis token revocation operation unavailable");
            throw new TokenRevocationUnavailableException();
        }
    }

    public void storeRefreshToken(String email, String refreshToken) {
        try {
            redisTemplate.opsForValue().set(
                    REFRESH_PREFIX + email,
                    refreshToken,
                    12, TimeUnit.HOURS
            );
        } catch (Exception exception) {
            log.error("Redis refresh-token operation unavailable");
            throw new TokenRevocationUnavailableException();
        }
    }

    public boolean isValidRefreshToken(String email, String token) {
        try {
            Object stored = redisTemplate.opsForValue().get(REFRESH_PREFIX + email);
            return stored != null && stored.equals(token);
        } catch (Exception exception) {
            log.error("Redis refresh-token operation unavailable");
            throw new TokenRevocationUnavailableException();
        }
    }

    public void deleteRefreshToken(String email) {
        try {
            redisTemplate.delete(REFRESH_PREFIX + email);
        } catch (Exception exception) {
            log.error("Redis refresh-token operation unavailable");
            throw new TokenRevocationUnavailableException();
        }
    }

}
