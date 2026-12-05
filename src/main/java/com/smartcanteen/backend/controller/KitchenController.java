package com.smartcanteen.backend.controller;

import com.smartcanteen.backend.dto.common.ApiResponse;
import com.smartcanteen.backend.dto.response.OrderResponseDTO;

import com.smartcanteen.backend.dto.response.scheduling.KitchenScheduleSnapshotResponseDTO;
import com.smartcanteen.backend.dto.response.scheduling.KitchenTaskExecutionResponseDTO;

import com.smartcanteen.backend.entity.OrderStatus;
import com.smartcanteen.backend.entity.TaskExecutionStatus;

import com.smartcanteen.backend.service.CanteenService;
import com.smartcanteen.backend.service.OrderService;
import com.smartcanteen.backend.service.scheduling.TaskExecutionService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import org.springframework.security.access.prepost.PreAuthorize;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@PreAuthorize("hasRole('KITCHEN')")
@RestController
@RequestMapping("/kitchen")
@RequiredArgsConstructor
public class KitchenController {

    private final OrderService orderService;

    private final CanteenService canteenService;

    private final TaskExecutionService taskExecutionService;


    @GetMapping("/orders")
    public ResponseEntity<ApiResponse<List<OrderResponseDTO>>>
    getKitchenOrders() {

        List<OrderResponseDTO> orders =
                orderService.getKitchenOrdersSortedByPriority();

        return ResponseEntity.ok(

                ApiResponse.<List<OrderResponseDTO>>builder()

                        .success(true)

                        .message("Kitchen orders fetched")

                        .data(orders)

                        .build()
        );
    }


    @GetMapping("/schedule")
    public ResponseEntity<ApiResponse<KitchenScheduleSnapshotResponseDTO>>
    getKitchenSchedule() {

        KitchenScheduleSnapshotResponseDTO schedule =
                orderService.getKitchenScheduleSnapshot();

        if (taskExecutionService.isEnabled()
                && !taskExecutionService.isExecutionAwareSchedulingEnabled()) {

            taskExecutionService.enrichHttpSchedule(schedule);
        }

        return ResponseEntity.ok(

                ApiResponse.<KitchenScheduleSnapshotResponseDTO>builder()

                        .success(true)

                        .message("Kitchen schedule fetched")

                        .data(schedule)

                        .build()
        );
    }


    @PatchMapping("orders/{orderId}/status")
    public ResponseEntity<ApiResponse<OrderResponseDTO>>
    updateStatus(

            @PathVariable Long orderId,

            @RequestParam OrderStatus status
    ) {

        OrderResponseDTO order =
                orderService.updateOrderStatus(
                        orderId,
                        status
                );

        return ResponseEntity.ok(

                ApiResponse.<OrderResponseDTO>builder()

                        .success(true)

                        .message("Order status updated")

                        .data(order)

                        .build()
        );
    }


    @PostMapping("/orders/{orderId}/items/{orderItemId}/executions")
    public ResponseEntity<ApiResponse<KitchenTaskExecutionResponseDTO>>
    dispatchTask(

            @PathVariable String orderId,

            @PathVariable String orderItemId,

            @RequestParam(required = false)
            String previousExecutionId
    ) {

        taskExecutionService.requireEnabled();

        Long previous = previousExecutionId == null

                ? null

                : positiveId(
                previousExecutionId,
                "previousExecutionId"
        );


        TaskExecutionService.DispatchResult result =
                taskExecutionService.dispatch(

                        positiveId(orderId, "orderId"),

                        positiveId(orderItemId, "orderItemId"),

                        previous
                );


        HttpStatus responseStatus = result.created()

                ? HttpStatus.CREATED

                : HttpStatus.OK;


        String message = result.created()

                ? "Task dispatched"

                : "Existing task execution returned";


        return ResponseEntity

                .status(responseStatus)

                .body(

                        ApiResponse
                                .<KitchenTaskExecutionResponseDTO>builder()

                                .success(true)

                                .message(message)

                                .data(result.execution())

                                .build()
                );
    }


    @PostMapping(
            "/orders/{orderId}/items/{orderItemId}"
                    + "/executions/{executionId}"
                    + "/{action:start|complete|abandon}"
    )
    public ResponseEntity<ApiResponse<KitchenTaskExecutionResponseDTO>>
    updateTaskExecution(

            @PathVariable String orderId,

            @PathVariable String orderItemId,

            @PathVariable String executionId,

            @PathVariable String action
    ) {

        taskExecutionService.requireEnabled();


        TaskExecutionStatus target = switch (action) {

            case "start" ->
                    TaskExecutionStatus.IN_PROGRESS;

            case "complete" ->
                    TaskExecutionStatus.COMPLETED;

            case "abandon" ->
                    TaskExecutionStatus.ABANDONED;

            default ->
                    throw new ResponseStatusException(

                            HttpStatus.BAD_REQUEST,

                            "Invalid execution action"
                    );
        };


        KitchenTaskExecutionResponseDTO execution =
                taskExecutionService.transition(

                        positiveId(orderId, "orderId"),

                        positiveId(orderItemId, "orderItemId"),

                        positiveId(executionId, "executionId"),

                        target
                );


        return ResponseEntity.ok(

                ApiResponse
                        .<KitchenTaskExecutionResponseDTO>builder()

                        .success(true)

                        .message("Task execution updated")

                        .data(execution)

                        .build()
        );
    }


    @PostMapping("/canteen/kitchen-ready")
    public ResponseEntity<String> kitchenReady() {

        canteenService.setKitchenReady();

        return ResponseEntity.ok("Kitchen is ready");
    }


    private static long positiveId(
            String value,
            String name
    ) {

        try {

            long id = Long.parseLong(value);

            if (id > 0) {
                return id;
            }

        } catch (NumberFormatException ignored) {

            // Handled by the BAD_REQUEST response below.
        }

        throw new ResponseStatusException(

                HttpStatus.BAD_REQUEST,

                name + " must be a positive integer"
        );
    }
}
