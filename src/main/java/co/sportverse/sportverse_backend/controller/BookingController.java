package co.sportverse.sportverse_backend.controller;

import co.sportverse.sportverse_backend.dto.ApiResponse;
import co.sportverse.sportverse_backend.dto.BookingItemResponse;
import co.sportverse.sportverse_backend.dto.CreateBookingRequest;
import co.sportverse.sportverse_backend.service.BookingService;
import co.sportverse.sportverse_backend.service.PartnerTokenService;
import co.sportverse.sportverse_backend.service.SlotTakenException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.bson.types.ObjectId;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/bookings")
@CrossOrigin(origins = {
        "https://sportverse.co.in",
        "http://localhost:8083"
})
public class BookingController {

    private static final Logger logger = LoggerFactory.getLogger(BookingController.class);

    @Autowired
    private BookingService bookingService;

    @Autowired
    private PartnerTokenService partnerTokenService;

    @GetMapping("/user/{userId}")
    public ResponseEntity<ApiResponse> getBookingsByUser(@PathVariable String userId) {
        logger.info("GET /api/bookings/user/{} - Fetching bookings (userId/phone)", userId);
        try {
            if (userId == null || userId.trim().isEmpty()) {
                logger.warn("GET /api/bookings/user/{} - Validation failed: userId/phone is required", userId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "userId/phone is required"));
            }
            // userId param is used for phone number (without +91) - look up user by phone and get bookings
            List<BookingItemResponse> bookings = bookingService.getUserBookingsByMobileNumber(userId.trim());
            logger.info("GET /api/bookings/user/{} - Successfully retrieved {} bookings", userId, bookings.size());
            return ResponseEntity.ok(new ApiResponse(true, "Bookings retrieved successfully", bookings));
        } catch (Exception e) {
            logger.error("GET /api/bookings/user/{} - Error fetching bookings", userId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error fetching bookings: " + e.getMessage()));
        }
    }

    @GetMapping("/partner/{partnerId}")
    public ResponseEntity<ApiResponse> getBookingsByPartner(
            @PathVariable String partnerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate before,
            @RequestParam(required = false) String beforeId,
            @RequestParam(defaultValue = "30") int limit,
            @RequestParam(required = false) String status,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        logger.info("GET /api/bookings/partner/{} - Fetching bookings for partner", partnerId);
        try {
            if (partnerId == null || partnerId.trim().isEmpty()) {
                logger.warn("GET /api/bookings/partner/{} - Validation failed: partnerId is required", partnerId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "partnerId is required"));
            }
            if (from != null && before != null) {
                return ResponseEntity.badRequest().body(new ApiResponse(false, "Use either from or before, not both"));
            }
            if (beforeId != null && !ObjectId.isValid(beforeId)) {
                return ResponseEntity.badRequest().body(new ApiResponse(false, "beforeId is not a booking id"));
            }
            // Without signing in, this list can be read by anyone, so customers' names and cancelled bookings stay out of it.
            boolean owner = partnerId.trim().equals(partnerTokenService.partnerIdFrom(authorization));
            boolean cancelled = "cancelled".equalsIgnoreCase(status);
            if (status != null && !cancelled) {
                return ResponseEntity.badRequest().body(new ApiResponse(false, "status can only be cancelled"));
            }
            if (cancelled && from != null) {
                return ResponseEntity.badRequest().body(new ApiResponse(false, "Use before, not from, with cancelled bookings"));
            }
            if (cancelled && !owner) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiResponse(false, "Please sign in again"));
            }
            List<BookingItemResponse> bookings = cancelled
                    ? bookingService.getPartnerCancelledBookings(partnerId.trim(), before, beforeId, limit)
                    : before != null
                    ? bookingService.getPartnerBookingsBefore(partnerId.trim(), before, beforeId, limit)
                    : from != null
                    ? bookingService.getPartnerBookingsFrom(partnerId.trim(), from)
                    : bookingService.getPartnerBookings(partnerId.trim());
            if (owner) {
                bookingService.addCustomers(bookings);
            }
            logger.info("GET /api/bookings/partner/{} - Successfully retrieved {} bookings", partnerId, bookings.size());
            return ResponseEntity.ok(new ApiResponse(true, "Partner bookings retrieved successfully", bookings));
        } catch (Exception e) {
            logger.error("GET /api/bookings/partner/{} - Error fetching partner bookings", partnerId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error fetching partner bookings: " + e.getMessage()));
        }
    }

    @PostMapping
    public ResponseEntity<ApiResponse> createBooking(@RequestBody CreateBookingRequest request) {
        logger.info("POST /api/bookings - Creating booking. partnerId: {}, venueId: {}, userId: {}, date: {}, slots count: {}", 
                request.getPartnerId(), request.getVenueId(), request.getUserId(), request.getDate(),
                request.getSlots() != null ? request.getSlots().size() : 0);
        try {
            // Validate required fields
            if (request.getPartnerId() == null || request.getPartnerId().trim().isEmpty()) {
                logger.warn("POST /api/bookings - Validation failed: partnerId is required");
                return ResponseEntity.badRequest().body(new ApiResponse(false, "partnerId is required"));
            }
            if (request.getVenueId() == null || request.getVenueId().trim().isEmpty()) {
                logger.warn("POST /api/bookings - Validation failed: venueId is required");
                return ResponseEntity.badRequest().body(new ApiResponse(false, "venueId is required"));
            }
            if (request.getUserId() == null || request.getUserId().trim().isEmpty()) {
                logger.warn("POST /api/bookings - Validation failed: userId is required");
                return ResponseEntity.badRequest().body(new ApiResponse(false, "userId is required"));
            }
            if (request.getDate() == null || request.getDate().trim().isEmpty()) {
                logger.warn("POST /api/bookings - Validation failed: date is required");
                return ResponseEntity.badRequest().body(new ApiResponse(false, "date is required (yyyy-MM-dd)"));
            }
            if (request.getSlots() == null || request.getSlots().isEmpty()) {
                logger.warn("POST /api/bookings - Validation failed: slots are required");
                return ResponseEntity.badRequest().body(new ApiResponse(false, "slots are required"));
            }

            // Create booking with provided status and paymentStatus
            String bookingId = bookingService.createBooking(
                    request.getPartnerId().trim(),
                    request.getUserId().trim(),
                    request.getVenueId().trim(),
                    request.getSlots(),
                    request.getDate().trim(),
                    request.getStatus(),
                    request.getPaymentStatus(),
                    request.getPaymentScreenshotUrl(),
                    request.getCustomerName()
            );

            logger.info("POST /api/bookings - Successfully created booking. bookingId: {}, status: {}, paymentStatus: {}", 
                    bookingId, request.getStatus(), request.getPaymentStatus());
            return ResponseEntity.ok(new ApiResponse(true, "Booking created successfully", bookingId));
        } catch (SlotTakenException e) {
            logger.warn("POST /api/bookings - Slot already booked. venueId: {}, date: {}", request.getVenueId(), request.getDate());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResponse(false, e.getMessage()));
        } catch (Exception e) {
            logger.error("POST /api/bookings - Error creating booking. partnerId: {}, venueId: {}, userId: {}", 
                    request.getPartnerId(), request.getVenueId(), request.getUserId(), e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error creating booking: " + e.getMessage()));
        }
    }

    @GetMapping("/user/mobile/{mobileNumber}")
    public ResponseEntity<ApiResponse> getBookingsByMobileNumber(@PathVariable String mobileNumber) {
        logger.info("GET /api/bookings/user/mobile/{} - Fetching bookings by mobile number", mobileNumber);
        try {
            if (mobileNumber == null || mobileNumber.trim().isEmpty()) {
                logger.warn("GET /api/bookings/user/mobile/{} - Validation failed: Mobile number is required", mobileNumber);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "Mobile number is required"));
            }

            // Use mobile number as-is (no formatting)
            String phoneNumber = mobileNumber.trim();
            List<BookingItemResponse> bookings = bookingService.getUserBookingsByMobileNumber(phoneNumber);
            logger.info("GET /api/bookings/user/mobile/{} - Successfully retrieved {} bookings", mobileNumber, bookings.size());
            return ResponseEntity.ok(new ApiResponse(true, "Bookings retrieved successfully", bookings));
        } catch (Exception e) {
            logger.error("GET /api/bookings/user/mobile/{} - Error fetching bookings", mobileNumber, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error fetching bookings: " + e.getMessage()));
        }
    }

    @PostMapping("/{bookingId}/confirm")
    public ResponseEntity<ApiResponse> confirmBooking(@PathVariable String bookingId) {
        logger.info("POST /api/bookings/{}/confirm - Confirming booking", bookingId);
        try {
            if (bookingId == null || bookingId.trim().isEmpty()) {
                logger.warn("POST /api/bookings/{}/confirm - Validation failed: bookingId is required", bookingId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "bookingId is required"));
            }

            boolean confirmed = bookingService.confirmBooking(bookingId.trim());
            if (!confirmed) {
                logger.warn("POST /api/bookings/{}/confirm - Booking not found", bookingId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "Booking not found"));
            }

            logger.info("POST /api/bookings/{}/confirm - Successfully confirmed booking", bookingId);
            return ResponseEntity.ok(new ApiResponse(true, "Booking confirmed successfully"));
        } catch (SlotTakenException e) {
            logger.warn("POST /api/bookings/{}/confirm - Slot already booked", bookingId);
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResponse(false, e.getMessage()));
        } catch (IllegalArgumentException e) {
            logger.warn("POST /api/bookings/{}/confirm - Invalid request: {}", bookingId, e.getMessage());
            return ResponseEntity.badRequest().body(new ApiResponse(false, e.getMessage()));
        } catch (Exception e) {
            logger.error("POST /api/bookings/{}/confirm - Error confirming booking", bookingId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error confirming booking: " + e.getMessage()));
        }
    }

    @DeleteMapping("/{bookingId}")
    public ResponseEntity<ApiResponse> cancelBooking(
            @PathVariable String bookingId,
            @RequestParam(required = false) String reason) {
        logger.info("DELETE /api/bookings/{} - Cancelling booking", bookingId);
        try {
            if (bookingId == null || bookingId.trim().isEmpty()) {
                logger.warn("DELETE /api/bookings/{} - Validation failed: bookingId is required", bookingId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "bookingId is required"));
            }

            boolean cancelled = bookingService.cancelBooking(bookingId.trim(), "MOVED".equals(reason));
            if (!cancelled) {
                logger.warn("DELETE /api/bookings/{} - Booking not found", bookingId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "Booking not found"));
            }

            logger.info("DELETE /api/bookings/{} - Successfully cancelled booking", bookingId);
            return ResponseEntity.ok(new ApiResponse(true, "Booking cancelled successfully"));
        } catch (IllegalArgumentException e) {
            logger.warn("DELETE /api/bookings/{} - Invalid request: {}", bookingId, e.getMessage());
            return ResponseEntity.badRequest().body(new ApiResponse(false, e.getMessage()));
        } catch (Exception e) {
            logger.error("DELETE /api/bookings/{} - Error cancelling booking", bookingId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error cancelling booking: " + e.getMessage()));
        }
    }
}


