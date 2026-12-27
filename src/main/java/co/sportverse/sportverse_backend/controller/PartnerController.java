package co.sportverse.sportverse_backend.controller;

import co.sportverse.sportverse_backend.dto.ApiResponse;
import co.sportverse.sportverse_backend.dto.DeviceRequest;
import co.sportverse.sportverse_backend.dto.ExpoTokenRequest;
import co.sportverse.sportverse_backend.repository.PartnerRepository;
import co.sportverse.sportverse_backend.service.BookingService;
import co.sportverse.sportverse_backend.service.PartnerTokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/partners")
@CrossOrigin(origins = {
        "https://sportverse.co.in",
        "http://localhost:8083"
})
public class PartnerController {

    private static final Logger logger = LoggerFactory.getLogger(PartnerController.class);

    @Autowired
    private PartnerRepository partnerRepository;

    @Autowired
    private BookingService bookingService;

    @Autowired
    private PartnerTokenService partnerTokenService;

    /** The partner comes from the sign-in token, never from the request, so nobody can read another partner's numbers. */
    @GetMapping("/me/cancellations")
    public ResponseEntity<ApiResponse> cancellations(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        String partnerId = partnerTokenService.partnerIdFrom(authorization);
        if (partnerId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiResponse(false, "Please sign in again"));
        }
        try {
            return ResponseEntity.ok(new ApiResponse(true, "Cancellations this week", bookingService.getCancellationsThisWeek(partnerId)));
        } catch (Exception e) {
            logger.error("GET /api/partners/me/cancellations - Error for partner {}", partnerId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Could not load cancellations"));
        }
    }

    /** Alerts name customers' bookings, so a phone must be signed in to receive them. */
    @PostMapping("/me/devices")
    public ResponseEntity<ApiResponse> addDevice(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody DeviceRequest request) {
        String partnerId = partnerTokenService.partnerIdFrom(authorization);
        if (partnerId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiResponse(false, "Please sign in again"));
        }
        if (request.token() == null || request.token().isBlank()) {
            return ResponseEntity.badRequest().body(new ApiResponse(false, "token is required"));
        }
        try {
            return partnerRepository.addDevice(partnerId, request.token().trim())
                    ? ResponseEntity.ok(new ApiResponse(true, "Alerts are on for this phone"))
                    : ResponseEntity.badRequest().body(new ApiResponse(false, "Partner not found"));
        } catch (Exception e) {
            logger.error("POST /api/partners/me/devices - Error for partner {}", partnerId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Could not turn on alerts"));
        }
    }

    @PostMapping("/{partnerId}/expo-token")
    public ResponseEntity<ApiResponse> updateExpoToken(
            @PathVariable String partnerId,
            @RequestBody ExpoTokenRequest request) {
        logger.info("POST /api/partners/{}/expo-token - Updating Expo token for partner", partnerId);
        try {
            if (partnerId == null || partnerId.trim().isEmpty()) {
                logger.warn("POST /api/partners/{}/expo-token - Validation failed: partnerId is required", partnerId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "partnerId is required"));
            }
            if (request == null || request.getExpoToken() == null || request.getExpoToken().trim().isEmpty()) {
                logger.warn("POST /api/partners/{}/expo-token - Validation failed: expoToken is required", partnerId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "expoToken is required"));
            }

            boolean updated = partnerRepository.addExpoToken(partnerId.trim(), request.getExpoToken().trim());
            if (!updated) {
                logger.warn("POST /api/partners/{}/expo-token - Partner not found", partnerId);
                return ResponseEntity.badRequest().body(new ApiResponse(false, "Partner not found"));
            }

            logger.info("POST /api/partners/{}/expo-token - Successfully added Expo token", partnerId);
            return ResponseEntity.ok(new ApiResponse(true, "Expo token added successfully"));
        } catch (Exception e) {
            logger.error("POST /api/partners/{}/expo-token - Error updating Expo token", partnerId, e);
            return ResponseEntity.internalServerError().body(new ApiResponse(false, "Error updating Expo token: " + e.getMessage()));
        }
    }
}

