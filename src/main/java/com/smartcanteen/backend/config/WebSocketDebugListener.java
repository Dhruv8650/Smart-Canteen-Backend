package com.smartcanteen.backend.config;

import org.springframework.context.event.EventListener;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

@Component
@Slf4j
public class WebSocketDebugListener {
    @EventListener
    public void handleSessionConnect(SessionConnectEvent event) {
        log.debug("STOMP CONNECT received");
    }

    @EventListener
    public void handleSessionSubscribe(SessionSubscribeEvent event) {
        log.debug("STOMP SUBSCRIBE received");
    }

}



