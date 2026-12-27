package co.sportverse.sportverse_backend.repository;

import co.sportverse.sportverse_backend.entity.BookingStatus;
import co.sportverse.sportverse_backend.entity.PaymentStatus;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gte;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.ne;
import static com.mongodb.client.model.Filters.or;
import static com.mongodb.client.model.Sorts.descending;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.set;

@Component
public class BookingRepository {

    private static final String MOVED = "MOVED";

    private final MongoCollection<Document> bookingsCollection;

    @Autowired
    public BookingRepository(MongoClient mongoClient) {
        MongoDatabase database = mongoClient.getDatabase("sportverse");
        this.bookingsCollection = database.getCollection("bookings");
    }

    public void setOrderCreated(String bookingId, String orderId, int amount, String currency) {
        Bson filter = eq("bookingId", bookingId);
        Document paymentDoc = new Document("orderId", orderId)
                .append("paymentId", null)
                .append("signature", null);
        bookingsCollection.updateOne(filter, combine(
                set("status", PaymentStatus.PENDING.name()),
                set("amount", amount),
                set("payment", paymentDoc)
        ));
    }

    public void updatePaymentStatus(String bookingId, PaymentStatus status, String orderId, String paymentId, String signature) {
        Bson filter = eq("bookingId", bookingId);
        Document paymentDoc = new Document("orderId", orderId)
                .append("paymentId", paymentId)
                .append("signature", signature);
        bookingsCollection.updateOne(filter, combine(
                set("status", status.name()),
                set("payment", paymentDoc)
        ));
    }

    public String createBooking(String userId, String venueId, List<String> slotIds, String date, int amount, String razorpayOrderId) {
        Instant now = java.time.Instant.now();
        List<String> slotIdList = new ArrayList<>();
        if (slotIds != null) {
            slotIdList.addAll(slotIds);
        }
        Document booking = new Document()
                .append("userId", userId)
                .append("venueId", new org.bson.types.ObjectId(venueId))
                .append("slotIds", slotIdList)
                .append("date", date)
                .append("amount", amount)
                .append("payment", new Document()
                        .append("razorpayOrderId", razorpayOrderId)
                        .append("razorpayPaymentId", null)
                        .append("razorpaySignature", null)
                        .append("status", PaymentStatus.PENDING.name())
                )
                .append("bookingStatus", BookingStatus.INITIATED.name())
                .append("createdAt", now)
                .append("updatedAt", now);
        bookingsCollection.insertOne(booking);
        return booking.getObjectId("_id").toString();
    }

    public void updateRazorpayOrderId(String bookingId, String razorpayOrderId) {
        Bson filter = eq("_id", new org.bson.types.ObjectId(bookingId));
        java.time.Instant now = java.time.Instant.now();
        bookingsCollection.updateOne(filter, combine(
                set("payment.razorpayOrderId", razorpayOrderId),
                set("updatedAt", now)
        ));
    }

    public void deleteById(String bookingId) {
        if (bookingId == null || bookingId.trim().isEmpty()) {
            throw new IllegalArgumentException("Booking ID is required");
        }
        Bson filter = eq("_id", new org.bson.types.ObjectId(bookingId.trim()));
        bookingsCollection.deleteOne(filter);
    }

    public Document findByRazorpayOrderId(String razorpayOrderId) {
        Bson filter = eq("payment.razorpayOrderId", razorpayOrderId);
        return bookingsCollection.find(filter).first();
    }

    public void updatePaymentByOrderId(String razorpayOrderId, PaymentStatus paymentStatus, String paymentId, String signature, BookingStatus bookingStatus) {
        Bson filter = eq("payment.razorpayOrderId", razorpayOrderId);
        java.time.Instant now = java.time.Instant.now();
        bookingsCollection.updateOne(filter, combine(
                set("payment.razorpayPaymentId", paymentId),
                set("payment.razorpaySignature", signature),
                set("payment.status", paymentStatus.name()),
                set("bookingStatus", bookingStatus.name()),
                set("updatedAt", now)
        ));
    }

    public void updatePaymentByOrderId(ClientSession session, String razorpayOrderId, PaymentStatus paymentStatus, String paymentId, String signature, BookingStatus bookingStatus) {
        Bson filter = eq("payment.razorpayOrderId", razorpayOrderId);
        java.time.Instant now = java.time.Instant.now();
        bookingsCollection.updateOne(session, filter, combine(
                set("payment.razorpayPaymentId", paymentId),
                set("payment.razorpaySignature", signature),
                set("payment.status", paymentStatus.name()),
                set("bookingStatus", bookingStatus.name()),
                set("updatedAt", now)
        ));
    }

    public java.util.List<Document> findByUserId(String userId) {
        // Match both: userId as string (manual) and userId as ObjectId (Razorpay)
        Bson filter;
        try {
            org.bson.types.ObjectId oid = new org.bson.types.ObjectId(userId);
            filter = or(eq("userId", userId), eq("userId", oid));
        } catch (IllegalArgumentException e) {
            filter = eq("userId", userId);
        }
        return bookingsCollection.find(filter)
                .sort(descending("createdAt"))
                .into(new java.util.ArrayList<>());
    }

    public List<Document> findActive(List<String> venueIds) {
        return bookingsCollection.find(active(venueIds)).sort(descending("createdAt")).into(new ArrayList<>());
    }

    /** Dates are stored as yyyy-MM-dd text, so comparing them as text also orders them by day. */
    public List<Document> findActiveFrom(List<String> venueIds, String from) {
        Bson filter = and(active(venueIds), or(gte("date", from), eq("bookingStatus", BookingStatus.PENDING.name())));
        return bookingsCollection.find(filter).sort(descending("createdAt")).into(new ArrayList<>());
    }

    public List<Document> findActiveBefore(List<String> venueIds, String before, org.bson.types.ObjectId beforeId, int limit) {
        return page(and(active(venueIds), olderThan(before, beforeId)), limit);
    }

    /** Bookings that were moved to another slot are left out, because the customer still has a booking. */
    public List<Document> findCancelled(List<String> venueIds, String before, org.bson.types.ObjectId beforeId, int limit) {
        Bson cancelled = and(
                in("venueId", venueIds.stream().map(org.bson.types.ObjectId::new).toList()),
                eq("bookingStatus", BookingStatus.CANCELLED.name()),
                ne("cancelReason", MOVED));
        return page(before == null ? cancelled : and(cancelled, olderThan(before, beforeId)), limit);
    }

    private List<Document> page(Bson filter, int limit) {
        return bookingsCollection.find(filter).sort(descending("date", "_id")).limit(limit).into(new ArrayList<>());
    }

    private static Bson olderThan(String before, org.bson.types.ObjectId beforeId) {
        return beforeId == null ? lt("date", before)
                : or(lt("date", before), and(eq("date", before), lt("_id", beforeId)));
    }

    private static Bson active(List<String> venueIds) {
        return and(
                in("venueId", venueIds.stream().map(org.bson.types.ObjectId::new).toList()),
                ne("bookingStatus", BookingStatus.CANCELLED.name())
        );
    }

    public String createBookingDirect(String partnerId, String userId, String venueId, List<co.sportverse.sportverse_backend.dto.CreateBookingRequest.SlotDto> slotDtos, String date, int amount, String status, String paymentStatus, String paymentScreenshotUrl, String customerName) {
        Instant now = Instant.now();
        List<Document> slotsList = new ArrayList<>();
        if (slotDtos != null) {
            for (co.sportverse.sportverse_backend.dto.CreateBookingRequest.SlotDto slotDto : slotDtos) {
                Document slotDoc = new Document()
                        .append("slotId", slotDto.getSlotId())
                        .append("startTime", slotDto.getStartTime())
                        .append("endTime", slotDto.getEndTime())
                        .append("startTimeAmPm", slotDto.getStartTimeAmPm())
                        .append("endTimeAmPm", slotDto.getEndTimeAmPm())
                        .append("price", slotDto.getPrice())
                        .append("isBooked", slotDto.isBooked());
                slotsList.add(slotDoc);
            }
        }
        
        // Use provided status and paymentStatus, or default values
        String bookingStatusValue = (status != null && !status.trim().isEmpty()) ? status.trim() : BookingStatus.PENDING.name();
        String paymentStatusValue = (paymentStatus != null && !paymentStatus.trim().isEmpty()) ? paymentStatus.trim() : PaymentStatus.PENDING.name();
        
        Document booking = new Document()
                .append("partnerId", partnerId)
                .append("userId", userId)
                .append("venueId", new org.bson.types.ObjectId(venueId))
                .append("slots", slotsList)
                .append("date", date)
                .append("amount", amount)
                .append("payment", new Document()
                        .append("razorpayOrderId", null)
                        .append("razorpayPaymentId", null)
                        .append("razorpaySignature", null)
                        .append("status", paymentStatusValue)
                )
                .append("bookingStatus", bookingStatusValue)
                .append("createdAt", now)
                .append("updatedAt", now)
                .append("paymentScreenshotUrl", paymentScreenshotUrl);
        if (customerName != null) {
            booking.append("customerName", customerName);
        }
        bookingsCollection.insertOne(booking);
        return booking.getObjectId("_id").toString();
    }
    
    public Document findById(String bookingId) {
        if (bookingId == null || bookingId.trim().isEmpty()) {
            return null;
        }
        try {
            Bson filter = eq("_id", new org.bson.types.ObjectId(bookingId.trim()));
            return bookingsCollection.find(filter).first();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
    
    public void confirmBooking(String bookingId) {
        if (bookingId == null || bookingId.trim().isEmpty()) {
            throw new IllegalArgumentException("Booking ID is required");
        }
        try {
            Bson filter = eq("_id", new org.bson.types.ObjectId(bookingId.trim()));
            Instant now = Instant.now();
            bookingsCollection.updateOne(filter, combine(
                    set("bookingStatus", BookingStatus.SUCCESS.name()),
                    set("payment.status", PaymentStatus.SUCCESS.name()),
                    set("updatedAt", now)
            ));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid booking ID format: " + bookingId);
        }
    }
    
    /** Confirmed bookings that were later cancelled, leaving out ones that were only moved to another slot. */
    public List<Document> findCancelledSince(List<String> venueIds, Instant since) {
        return bookingsCollection.find(cancelledSince(venueIds, since)).into(new ArrayList<>());
    }

    static Bson cancelledSince(List<String> venueIds, Instant since) {
        return and(
                in("venueId", venueIds.stream().map(org.bson.types.ObjectId::new).toList()),
                eq("bookingStatus", BookingStatus.CANCELLED.name()),
                eq("payment.status", PaymentStatus.SUCCESS.name()),
                gte("updatedAt", since),
                ne("cancelReason", MOVED)
        );
    }

    /** Statuses in which a booking has its slots; a request that is still waiting has none. */
    private static final List<String> HOLDING = List.of(BookingStatus.SUCCESS.name(), "CONFIRMED", BookingStatus.PAID.name());

    public static boolean holdsSlots(String bookingStatus) {
        return bookingStatus != null && HOLDING.contains(bookingStatus.trim().toUpperCase());
    }

    /** Old and online-paid bookings store only slot ids; the others store the whole slots. */
    public static List<String> slotIdsOf(Document booking) {
        List<Document> slots = booking.getList("slots", Document.class);
        if (slots == null || slots.isEmpty()) {
            return booking.getList("slotIds", String.class, List.of());
        }
        return slots.stream().map(slot -> slot.getString("slotId")).filter(java.util.Objects::nonNull).toList();
    }

    /** Confirmed bookings, other than {@code exceptId}, that have any of these slots. */
    public List<Document> findHolders(String venueId, String date, List<String> slotIds, org.bson.types.ObjectId exceptId) {
        return bookingsCollection.find(and(
                eq("venueId", new org.bson.types.ObjectId(venueId)),
                eq("date", date),
                in("bookingStatus", HOLDING),
                or(in("slots.slotId", slotIds), in("slotIds", slotIds)),
                ne("_id", exceptId)
        )).into(new ArrayList<>());
    }

    /** Returns the booking as it was just before it was cancelled, or null if there is no such booking. */
    public Document cancelBooking(String bookingId, boolean moved) {
        if (bookingId == null || bookingId.trim().isEmpty()) {
            throw new IllegalArgumentException("Booking ID is required");
        }
        try {
            Bson filter = eq("_id", new org.bson.types.ObjectId(bookingId.trim()));
            Instant now = Instant.now();
            return bookingsCollection.findOneAndUpdate(filter, combine(
                    set("bookingStatus", BookingStatus.CANCELLED.name()),
                    set("cancelReason", moved ? MOVED : null),
                    set("updatedAt", now)
            ));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid booking ID format: " + bookingId);
        }
    }
}


