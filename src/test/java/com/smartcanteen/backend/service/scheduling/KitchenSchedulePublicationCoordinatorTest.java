package com.smartcanteen.backend.service.scheduling;

import com.smartcanteen.backend.dto.response.OrderResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.service.OrderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KitchenSchedulePublicationCoordinatorTest {

    private final KitchenScheduleRefreshService refreshService =
            mock(KitchenScheduleRefreshService.class);
    private final SimpMessagingTemplate messagingTemplate =
            mock(SimpMessagingTemplate.class);
    private final ControlledExecutor executor = new ControlledExecutor();

    private KitchenSchedulePublicationCoordinator coordinator;
    private KitchenScheduleSnapshotResponseDTO schedule;
    private List<OrderResponseDTO> queue;
    private OrderService.KitchenSchedulingPublication publication;

    @BeforeEach
    void setUp() {
        schedule = new KitchenScheduleSnapshotResponseDTO(
                LocalDateTime.of(2026, 1, 1, 8, 0),
                1,
                1,
                null,
                List.of(),
                List.of()
        );
        queue = List.of();
        publication = new OrderService.KitchenSchedulingPublication(
                schedule,
                queue
        );

        when(refreshService.readCommittedPublication())
                .thenReturn(publication);

        coordinator = new KitchenSchedulePublicationCoordinator(
                refreshService,
                messagingTemplate,
                executor
        );
    }

    @AfterEach
    void tearDown() {
        coordinator.shutdown();
        executor.shutdownNow();
    }

    @Test
    void oneRequestPublishesBothPayloadsFromOneCalculation() {
        coordinator.requestRefresh();
        executor.runNext();

        verify(refreshService).readCommittedPublication();
        verify(messagingTemplate).convertAndSend(
                KitchenSchedulePublicationCoordinator.KITCHEN_SCHEDULE_TOPIC,
                schedule
        );
        verify(messagingTemplate).convertAndSend(
                KitchenSchedulePublicationCoordinator.KITCHEN_ORDERS_TOPIC,
                queue
        );
    }

    @Test
    void requestsCoalesceWithoutDuplicateCalculation() {
        coordinator.requestRefresh();
        coordinator.requestRefresh();
        coordinator.requestRefresh();

        assertEquals(1, executor.queuedTasks());
        executor.runNext();

        verify(refreshService).readCommittedPublication();
    }

    @Test
    void requestDuringCalculationTriggersAnotherRefresh() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();

        when(refreshService.readCommittedPublication()).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                started.countDown();
                await(release);
            }
            return publication;
        });

        coordinator.requestRefresh();
        ExecutorService runner = Executors.newSingleThreadExecutor();
        try {
            Future<?> worker = runner.submit(executor::runNext);
            assertTrue(started.await(10, TimeUnit.SECONDS));
            coordinator.requestRefresh();
            release.countDown();
            worker.get(10, TimeUnit.SECONDS);
            assertEquals(2, calls.get());
        } finally {
            release.countDown();
            runner.shutdownNow();
        }
    }

    @Test
    void requestDuringMessageSubmissionTriggersAnotherRefresh()
            throws Exception {
        CountDownLatch sendStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger activePublications = new AtomicInteger();
        AtomicInteger maximumActivePublications = new AtomicInteger();
        AtomicInteger scheduleSends = new AtomicInteger();

        doAnswer(invocation -> {
            int active = activePublications.incrementAndGet();
            maximumActivePublications.updateAndGet(
                    previous -> Math.max(previous, active)
            );
            try {
                if (scheduleSends.incrementAndGet() == 1) {
                    sendStarted.countDown();
                    await(release);
                }
                return null;
            } finally {
                activePublications.decrementAndGet();
            }
        }).when(messagingTemplate).convertAndSend(
                eq(KitchenSchedulePublicationCoordinator.KITCHEN_SCHEDULE_TOPIC),
                eq(schedule)
        );

        coordinator.requestRefresh();
        ExecutorService runner = Executors.newSingleThreadExecutor();
        try {
            Future<?> worker = runner.submit(executor::runNext);
            assertTrue(sendStarted.await(10, TimeUnit.SECONDS));

            coordinator.requestRefresh();
            release.countDown();
            worker.get(10, TimeUnit.SECONDS);

            verify(refreshService, org.mockito.Mockito.times(2))
                    .readCommittedPublication();
            assertEquals(1, maximumActivePublications.get());
        } finally {
            release.countDown();
            runner.shutdownNow();
        }
    }

    @Test
    void requestAfterWorkerBecomesIdleSchedulesSuccessor() {
        coordinator.requestRefresh();
        executor.runNext();

        coordinator.requestRefresh();
        assertEquals(1, executor.queuedTasks());
        executor.runNext();

        verify(refreshService, org.mockito.Mockito.times(2))
                .readCommittedPublication();
    }

    @Test
    void schedulingFailureDoesNotDisableLaterRefresh() {
        when(refreshService.readCommittedPublication())
                .thenThrow(new IllegalStateException("read failed"))
                .thenReturn(publication);

        coordinator.requestRefresh();
        executor.runNext();
        coordinator.requestRefresh();
        executor.runNext();

        verify(refreshService, org.mockito.Mockito.times(2))
                .readCommittedPublication();
        verify(messagingTemplate).convertAndSend(
                KitchenSchedulePublicationCoordinator.KITCHEN_SCHEDULE_TOPIC,
                schedule
        );
    }

    @Test
    void scheduleSendFailureStillAttemptsQueueSend() {
        doThrow(new IllegalStateException("schedule send failed"))
                .when(messagingTemplate)
                .convertAndSend(
                        KitchenSchedulePublicationCoordinator.KITCHEN_SCHEDULE_TOPIC,
                        schedule
                );

        coordinator.requestRefresh();
        executor.runNext();

        verify(messagingTemplate).convertAndSend(
                KitchenSchedulePublicationCoordinator.KITCHEN_ORDERS_TOPIC,
                queue
        );
    }

    @Test
    void queueSendFailureDoesNotDisableLaterRefresh() {
        doThrow(new IllegalStateException("queue send failed"))
                .when(messagingTemplate)
                .convertAndSend(
                        KitchenSchedulePublicationCoordinator.KITCHEN_ORDERS_TOPIC,
                        queue
                );

        coordinator.requestRefresh();
        executor.runNext();
        coordinator.requestRefresh();
        executor.runNext();

        verify(refreshService, org.mockito.Mockito.times(2))
                .readCommittedPublication();
    }

    @Test
    void rejectedSubmissionIsRecoverable() {
        executor.reject = true;
        coordinator.requestRefresh();

        verifyNoInteractions(refreshService);

        executor.reject = false;
        coordinator.requestRefresh();
        executor.runNext();

        verify(refreshService).readCommittedPublication();
    }

    @Test
    void shutdownPreventsNewWork() {
        coordinator.shutdown();
        coordinator.requestRefresh();

        assertEquals(0, executor.queuedTasks());
        verifyNoInteractions(refreshService);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static final class ControlledExecutor
            extends AbstractExecutorService {

        private final ConcurrentLinkedQueue<Runnable> tasks =
                new ConcurrentLinkedQueue<>();
        private volatile boolean reject;
        private volatile boolean shutdown;

        @Override
        public void execute(Runnable command) {
            if (reject || shutdown) {
                throw new RejectedExecutionException();
            }
            tasks.add(command);
        }

        void runNext() {
            Runnable task = tasks.poll();
            if (task == null) {
                throw new AssertionError("No queued coordinator task");
            }
            task.run();
        }

        int queuedTasks() {
            return tasks.size();
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            tasks.clear();
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown && tasks.isEmpty();
        }

        @Override
        public boolean awaitTermination(
                long timeout,
                TimeUnit unit
        ) {
            return true;
        }
    }
}
