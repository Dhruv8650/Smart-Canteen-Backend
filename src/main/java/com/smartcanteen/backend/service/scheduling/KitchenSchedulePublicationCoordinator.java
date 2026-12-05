package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.OrderResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.service.OrderService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class KitchenSchedulePublicationCoordinator {

    public static final String KITCHEN_SCHEDULE_TOPIC =
            "/topic/kitchen/schedule";

    public static final String KITCHEN_ORDERS_TOPIC =
            "/topic/kitchen/orders";

    private final KitchenScheduleRefreshService refreshService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ExecutorService executor;

    private final Object monitor = new Object();

    private boolean refreshPending;
    private boolean workerScheduled;
    private boolean closed;

    @Autowired
    public KitchenSchedulePublicationCoordinator(
            KitchenScheduleRefreshService refreshService,
            SimpMessagingTemplate messagingTemplate
    ) {
        this(
                refreshService,
                messagingTemplate,
                newExecutor()
        );
    }

    KitchenSchedulePublicationCoordinator(
            KitchenScheduleRefreshService refreshService,
            SimpMessagingTemplate messagingTemplate,
            ExecutorService executor
    ) {
        this.refreshService = Objects.requireNonNull(refreshService);
        this.messagingTemplate = Objects.requireNonNull(messagingTemplate);
        this.executor = Objects.requireNonNull(executor);
    }

    public void requestRefresh() {
        synchronized (monitor) {
            if (closed) {
                log.warn("Ignoring kitchen schedule refresh after shutdown");
                return;
            }

            refreshPending = true;

            if (workerScheduled) {
                return;
            }

            workerScheduled = true;

            try {
                executor.execute(this::consumePendingRefreshes);
            } catch (RejectedExecutionException exception) {
                workerScheduled = false;
                log.error(
                        "Unable to submit kitchen schedule refresh",
                        exception
                );
            }
        }
    }

    private void consumePendingRefreshes() {
        try {
            while (true) {
                synchronized (monitor) {
                    if (closed) {
                        refreshPending = false;
                        workerScheduled = false;
                        return;
                    }

                    if (!refreshPending) {
                        workerScheduled = false;
                        return;
                    }

                    refreshPending = false;
                }

                OrderService.KitchenSchedulingPublication publication;

                try {
                    publication = refreshService.readCommittedPublication();
                } catch (Exception exception) {
                    log.error(
                            "Kitchen schedule refresh calculation failed",
                            exception
                    );
                    continue;
                }

                publishSchedule(publication.schedule());
                publishKitchenQueue(publication.kitchenQueue());
            }
        } catch (RuntimeException exception) {
            log.error(
                    "Unexpected kitchen schedule refresh worker failure",
                    exception
            );
        } finally {
            synchronized (monitor) {
                workerScheduled = false;
            }
        }
    }

    private void publishSchedule(
            KitchenScheduleSnapshotResponseDTO schedule
    ) {
        try {
            messagingTemplate.convertAndSend(
                    KITCHEN_SCHEDULE_TOPIC,
                    schedule
            );
        } catch (RuntimeException exception) {
            log.error(
                    "Kitchen schedule WebSocket publication failed",
                    exception
            );
        }
    }

    private void publishKitchenQueue(
            java.util.List<OrderResponseDTO> kitchenQueue
    ) {
        try {
            messagingTemplate.convertAndSend(
                    KITCHEN_ORDERS_TOPIC,
                    kitchenQueue
            );
        } catch (RuntimeException exception) {
            log.error(
                    "Kitchen order queue WebSocket publication failed",
                    exception
            );
        }
    }

    @PreDestroy
    public void shutdown() {
        synchronized (monitor) {
            closed = true;
            refreshPending = false;
            workerScheduled = false;
        }

        executor.shutdown();

        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    private static ExecutorService newExecutor() {
        return new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1),
                runnable -> {
                    Thread thread = new Thread(
                            runnable,
                            "kitchen-schedule-publication"
                    );
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }
}
