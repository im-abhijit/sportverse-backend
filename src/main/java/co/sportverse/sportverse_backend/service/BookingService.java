package co.sportverse.sportverse_backend.service;

import co.sportverse.sportverse_backend.repository.UserRepository;
import co.sportverse.sportverse_backend.dto.CancellationStats;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import co.sportverse.sportverse_backend.dto.BookingItemResponse;
import co.sportverse.sportverse_backend.dto.VenueResponse;
import co.sportverse.sportverse_backend.entity.TimeSlot;
import co.sportverse.sportverse_backend.entity.Venue;
import co.sportverse.sportverse_backend.entity.VenueSlots;
import co.sportverse.sportverse_backend.entity.User;
import co.sportverse.sportverse_backend.repository.BookingRepository;
import co.sportverse.sportverse_backend.repository.PartnerRepository;
import co.sportverse.sportverse_backend.repository.SlotsRepository;
import co.sportverse.sportverse_backend.repository.VenueRepository;
import co.sportverse.sportverse_backend.service.UserService;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import org.bson.types.ObjectId;
import java.util.Map;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

@Service
public class BookingService {

    private static final Logger logger = LoggerFactory.getLogger(BookingService.class);

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_NAME_LENGTH = 60;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private VenueRepository venueRepository;

    @Autowired
    private SlotsRepository slotsRepository;

    @Autowired
    private PartnerRepository partnerRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private ExpoPushNotificationService expoPushNotificationService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private FirebaseNotificationService firebaseNotificationService;

    @Autowired
    private co.sportverse.sportverse_backend.service.NotificationService notificationService;

    public List<BookingItemResponse> getUserBookings(String userId) {
        List<BookingItemResponse> items = toItems(bookingRepository.findByUserId(userId));
        items.forEach(item -> item.setUserId(null));
        return items;
    }

    /** Every booking of the partner except cancelled ones, newest first. */
    public List<BookingItemResponse> getPartnerBookings(String partnerId) {
        return toItems(bookingRepository.findActive(partnerRepository.getVenueIdsByPartnerId(partnerId)));
    }

    /** Bookings played on or after {@code from}, plus requests still waiting for an answer whatever their date. */
    public List<BookingItemResponse> getPartnerBookingsFrom(String partnerId, LocalDate from) {
        return toItems(bookingRepository.findActiveFrom(partnerRepository.getVenueIdsByPartnerId(partnerId), from.toString()));
    }

    /**
     * One page of older bookings, latest date first. For the next page pass the date and id of the last booking received.
     * Fewer than {@code limit} results means there are no more.
     */
    public List<BookingItemResponse> getPartnerBookingsBefore(String partnerId, LocalDate before, String beforeId, int limit) {
        return toItems(bookingRepository.findActiveBefore(
                partnerRepository.getVenueIdsByPartnerId(partnerId), before.toString(), toObjectId(beforeId), pageSize(limit)));
    }

    /** One page of cancelled bookings, latest date first. Leave {@code before} out for the first page. */
    public List<BookingItemResponse> getPartnerCancelledBookings(String partnerId, LocalDate before, String beforeId, int limit) {
        return toItems(bookingRepository.findCancelled(partnerRepository.getVenueIdsByPartnerId(partnerId),
                before == null ? null : before.toString(), toObjectId(beforeId), pageSize(limit)));
    }

    private static ObjectId toObjectId(String id) {
        return id == null ? null : new ObjectId(id);
    }

    private static int pageSize(int limit) {
        return Math.max(1, Math.min(limit, MAX_PAGE_SIZE));
    }

    /** Fills in who made each booking. A booking holds either the customer's phone number or their account id. */
    public void addCustomers(List<BookingItemResponse> items) {
        Set<String> phones = new HashSet<>();
        Set<ObjectId> ids = new HashSet<>();
        for (BookingItemResponse item : items) {
            item.setCustomerName(item.getEnteredName());
            String userId = item.getAccountId() != null ? item.getAccountId() : item.getUserId();
            if (userId == null) {
                continue;
            }
            if (ObjectId.isValid(userId)) {
                ids.add(new ObjectId(userId));
            } else {
                phones.add(userId);
                phones.add(localPhone(userId));
            }
        }
        if (phones.isEmpty() && ids.isEmpty()) {
            return;
        }
        Map<String, User> users = new HashMap<>();
        for (User user : userRepository.findByPhonesOrIds(phones, ids)) {
            users.put(user.getId(), user);
            if (user.getPhone() != null) {
                users.put(localPhone(user.getPhone()), user);
            }
        }
        for (BookingItemResponse item : items) {
            String userId = item.getAccountId() != null ? item.getAccountId() : item.getUserId();
            if (userId == null) {
                continue;
            }
            boolean account = ObjectId.isValid(userId);
            User user = users.get(account ? userId : localPhone(userId));
            item.setCustomerPhone(!account ? userId : user == null ? null : user.getPhone());
            // Sign-up gives everyone a placeholder such as User_3210 until they enter their name.
            if (item.getEnteredName() == null && user != null && user.getName() != null && !user.getName().isBlank() && !user.getName().matches("User_\\d{4}")) {
                item.setCustomerName(user.getName().trim());
            }
        }
    }

    /** The last 10 digits, so that +91 98765 43210 and 9876543210 match. */
    private static String localPhone(String phone) {
        String digits = phone.replaceAll("\\D", "");
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    /** Loads each venue once for the whole list; a lookup per booking took 8 seconds for 800 bookings. */
    private List<BookingItemResponse> toItems(List<Document> bookingDocs) {
        Set<ObjectId> venueIds = new HashSet<>();
        bookingDocs.forEach(doc -> venueIds.add(doc.getObjectId("venueId")));
        Map<String, VenueResponse> venues = new HashMap<>();
        venueRepository.findByIds(venueIds).forEach(venue -> venues.put(venue.getId(), new VenueResponse(venue)));

        Map<String, List<TimeSlot>> slotsByVenueAndDate = new HashMap<>();
        List<BookingItemResponse> responses = new ArrayList<>();
        for (Document doc : bookingDocs) {
            BookingItemResponse item = new BookingItemResponse();
            item.setId(doc.getObjectId("_id").toString());
            String venueId = doc.getObjectId("venueId").toString();
            String date = doc.getString("date");
            item.setDate(date);
            item.setAmount(doc.getInteger("amount", 0));
            item.setBookingStatus(doc.getString("bookingStatus"));
            item.setPaymentScreenshotUrl(doc.getString("paymentScreenshotUrl"));
            item.setEnteredName(doc.getString("customerName"));
            if (doc.get("userId") instanceof ObjectId accountId) {
                item.setAccountId(accountId.toString());
            } else {
                item.setUserId(doc.getString("userId"));
            }
            Document paymentDoc = (Document) doc.get("payment");
            if (paymentDoc != null) {
                item.setPaymentStatus(paymentDoc.getString("status"));
            }
            item.setVenue(venues.get(venueId));

            List<Document> slotDocs = doc.getList("slots", Document.class);
            if (slotDocs != null && !slotDocs.isEmpty()) {
                item.setSlots(slotDocs.stream().map(BookingService::toTimeSlot).toList());
            } else {
                // Old bookings only stored slot ids
                List<String> slotIds = doc.getList("slotIds", String.class, List.of());
                item.setSlots(slotIds.isEmpty() ? List.of() : slotsByVenueAndDate
                        .computeIfAbsent(venueId + date, key -> loadSlots(venueId, date)).stream()
                        .filter(slot -> slotIds.contains(slot.getSlotId()))
                        .toList());
            }
            responses.add(item);
        }
        return responses;
    }

    private List<TimeSlot> loadSlots(String venueId, String date) {
        VenueSlots day = slotsRepository.findByVenueIdAndDate(venueId, date);
        return day == null || day.getSlots() == null ? List.of() : day.getSlots();
    }

    private static TimeSlot toTimeSlot(Document slotDoc) {
        TimeSlot slot = new TimeSlot();
        slot.setSlotId(slotDoc.getString("slotId"));
        slot.setStartTime(slotDoc.getString("startTime"));
        slot.setEndTime(slotDoc.getString("endTime"));
        slot.setStartTimeAmPm(slotDoc.getString("startTimeAmPm"));
        slot.setEndTimeAmPm(slotDoc.getString("endTimeAmPm"));
        if (slotDoc.get("price") instanceof Number price) {
            slot.setPrice(price.intValue());
        }
        slot.setBooked(slotDoc.getBoolean("isBooked", false));
        return slot;
    }

    public String createBooking(String partnerId, String userId, String venueId, List<co.sportverse.sportverse_backend.dto.CreateBookingRequest.SlotDto> slotDtos, String date, String status, String paymentStatus, String paymentScreenshotUrl, String customerName) {
        String name = customerName == null || customerName.isBlank() ? null : customerName.trim();
        if (name != null && name.length() > MAX_NAME_LENGTH) {
            name = name.substring(0, MAX_NAME_LENGTH);
        }
        // Calculate total amount from slot DTOs and extract slot IDs
        int totalAmount = 0;
        List<String> slotIds = new ArrayList<>();
        
        if (slotDtos != null && !slotDtos.isEmpty()) {
            for (co.sportverse.sportverse_backend.dto.CreateBookingRequest.SlotDto slotDto : slotDtos) {
                if (slotDto.getPrice() > 0) {
                    totalAmount += slotDto.getPrice();
                }
                if (slotDto.getSlotId() != null) {
                    slotIds.add(slotDto.getSlotId());
                }
            }
        }
        
        // Create booking with provided status and paymentStatus, storing complete slot details
        String bookingId = bookingRepository.createBookingDirect(partnerId, userId, venueId, slotDtos, date, totalAmount, status, paymentStatus, paymentScreenshotUrl, name);
        
        // Only mark slots as booked if both paymentStatus and status are SUCCESS
        // For booking status, SUCCESS or CONFIRMED are considered success states
        boolean shouldMarkBooked = paymentStatus != null && "SUCCESS".equalsIgnoreCase(paymentStatus.trim()) && 
                                   status != null && ("SUCCESS".equalsIgnoreCase(status.trim()));
        
        if (shouldMarkBooked && !slotIds.isEmpty()) {
            try {
                slotsRepository.markSlotsBooked(venueId, date, slotIds);
            } catch (Exception e) {
                // Log error but don't fail booking creation
                System.err.println("Failed to mark slots as booked: " + e.getMessage());
            }
        }

        // A booking stored without a status counts as PENDING
        if (status == null || status.isBlank() || "PENDING".equalsIgnoreCase(status.trim())) {
            alertPartner(partnerId, bookingId, venueId, date, slotIds);
        }

        // Send Expo notification if status and paymentStatus are PENDING
        boolean shouldSendNotification = paymentStatus != null && "PENDING".equalsIgnoreCase(paymentStatus.trim()) && 
                                        status != null && "PENDING".equalsIgnoreCase(status.trim());
        
        if (shouldSendNotification) {
            try {
                // Get Expo tokens for the partner
                List<String> expoTokens = partnerRepository.getExpoTokens(partnerId);
                if (expoTokens != null && !expoTokens.isEmpty()) {
                    // Get venue details for notification
                    Venue venue = venueRepository.findById(venueId);
                    String venueName = venue != null ? venue.getName() : "Unknown Venue";
                    
                    // Send notification to all tokens using Expo Server SDK
                    expoPushNotificationService.sendBookingNotification(
                            expoTokens,
                            bookingId,
                            venueName,
                            date,
                            String.valueOf(totalAmount)
                    );
                } else {
                    System.err.println("Expo tokens not found for partner: " + partnerId);
                }
            } catch (Exception e) {
                // Log error but don't fail booking creation
                System.err.println("Failed to send Expo notification: " + e.getMessage());
            }
        }
        
        return bookingId;
    }
    
    /** The booking is already saved, so a failed alert must never fail the request. */
    private void alertPartner(String partnerId, String bookingId, String venueId, String date, List<String> slotIds) {
        try {
            List<String> devices = partnerRepository.getDevices(partnerId);
            if (devices.isEmpty()) {
                return;
            }
            Venue venue = venueRepository.findById(venueId);
            List<String> gone = firebaseNotificationService.send(devices, Map.of(
                    "type", "booking_request",
                    "partnerId", partnerId,
                    "bookingId", bookingId,
                    "venueName", venue == null || venue.getName() == null ? "" : venue.getName(),
                    "date", date,
                    "slotIds", String.join(",", slotIds)));
            if (!gone.isEmpty()) {
                partnerRepository.removeDevices(partnerId, gone);
            }
        } catch (Exception e) {
            logger.error("Could not send the alert for booking {}", bookingId, e);
        }
    }

    public boolean confirmBooking(String bookingId) {
        if (bookingId == null || bookingId.trim().isEmpty()) {
            throw new IllegalArgumentException("Booking ID is required");
        }
        
        // Check if booking exists
        org.bson.Document booking = bookingRepository.findById(bookingId.trim());
        if (booking == null) {
            return false;
        }
        
        // Update booking status and payment status to SUCCESS
        bookingRepository.confirmBooking(bookingId.trim());
        
        // Mark slots as booked in the slots collection
        String venueId = booking.getObjectId("venueId").toString();
        String date = booking.getString("date");
        
        @SuppressWarnings("unchecked")
        List<Document> slotsDocs = (List<Document>) booking.get("slots");
        if (slotsDocs != null && !slotsDocs.isEmpty()) {
            List<String> slotIds = new ArrayList<>();
            for (Document slotDoc : slotsDocs) {
                String slotId = slotDoc.getString("slotId");
                if (slotId != null) {
                    slotIds.add(slotId);
                }
            }
            if (!slotIds.isEmpty()) {
                try {
                    slotsRepository.markSlotsBooked(venueId, date, slotIds);
                } catch (Exception e) {
                    System.err.println("Failed to mark slots as booked: " + e.getMessage());
                }
            }
        }
        
        return true;
    }

    public List<BookingItemResponse> getUserBookingsByMobileNumber(String mobileNumber) {
        if (mobileNumber == null || mobileNumber.trim().isEmpty()) {
            return new ArrayList<>();
        }
        String cleaned = mobileNumber.trim().replaceAll("\\s+", "");

        if (cleaned.startsWith("91") && cleaned.length() == 12) {
            cleaned = cleaned.substring(2);
        }
        return getUserBookings(cleaned);
    }
    
    /** Cancellations of confirmed bookings since Monday 00:00 India time; moved bookings do not count. */
    public CancellationStats getCancellationsThisWeek(String partnerId) {
        Instant monday = LocalDate.now(INDIA)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(INDIA)
                .toInstant();
        List<String> venueIds = partnerRepository.getVenueIdsByPartnerId(partnerId);
        if (venueIds.isEmpty()) {
            return new CancellationStats(0, 0);
        }
        List<Document> cancelled = bookingRepository.findCancelledSince(venueIds, monday);
        int amount = cancelled.stream().mapToInt(doc -> doc.getInteger("amount", 0)).sum();
        return new CancellationStats(cancelled.size(), amount);
    }

    /** @param moved the customer was rebooked into another slot, so this is not a lost booking */
    public boolean cancelBooking(String bookingId, boolean moved) {
        if (bookingId == null || bookingId.trim().isEmpty()) {
            throw new IllegalArgumentException("Booking ID is required");
        }
        
        // Check if booking exists
        org.bson.Document booking = bookingRepository.findById(bookingId.trim());
        if (booking == null) {
            return false;
        }
        
        // Update booking status to CANCELLED
        bookingRepository.cancelBooking(bookingId.trim(), moved);
        
        // Mark slots as free in the slots collection
        String venueId = booking.getObjectId("venueId").toString();
        String date = booking.getString("date");
        
        @SuppressWarnings("unchecked")
        List<Document> slotsDocs = (List<Document>) booking.get("slots");
        if (slotsDocs != null && !slotsDocs.isEmpty()) {
            List<String> slotIds = new ArrayList<>();
            for (Document slotDoc : slotsDocs) {
                String slotId = slotDoc.getString("slotId");
                if (slotId != null) {
                    slotIds.add(slotId);
                }
            }
            if (!slotIds.isEmpty()) {
                try {
                    slotsRepository.markSlotsFree(venueId, date, slotIds);
                } catch (Exception e) {
                    System.err.println("Failed to mark slots as free: " + e.getMessage());
                }
            }
        }
        
        return true;
    }
}


