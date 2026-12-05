package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.service.OrderService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Service
public class KitchenScheduleRefreshService {

    private final OrderService orderService;

    public KitchenScheduleRefreshService(OrderService orderService) {
        this.orderService = Objects.requireNonNull(orderService);
    }

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            isolation = Isolation.REPEATABLE_READ,
            readOnly = true
    )
    public OrderService.KitchenSchedulingPublication
    readCommittedPublication() {
        return orderService.getKitchenSchedulingPublication();
    }
}
