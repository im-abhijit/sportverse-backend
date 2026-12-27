package co.sportverse.sportverse_backend;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import de.bwaldvogel.mongo.MongoServer;
import de.bwaldvogel.mongo.MongoVersion;
import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the whole server against an in-memory MongoDB. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SlotRulesTest {
    private static final MongoServer MONGO = new MongoServer(new MemoryBackend().version(new MongoVersion() {
        // The driver refuses to talk to anything older than 4.2
        @Override public List<Integer> getVersionArray() { return List.of(4, 2, 0, 0); }
        @Override public int getWireVersion() { return 8; }
    }));
    private static final String ADDRESS = MONGO.bindAndGetConnectionString();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 27);

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("mongo.connection-string", () -> ADDRESS);
        for (String name : List.of("twilio.account.sid", "twilio.auth.token", "twilio.verification.service.sid", "razorpay.key_id",
                "razorpay.key_secret", "imagekit.url_endpoint", "imagekit.public_key", "imagekit.private_key")) {
            registry.add(name, () -> "test");
        }
        registry.add("PARTNER_TOKEN_SECRET", () -> "test-only-secret-test-only-secret");
    }

    @AfterAll
    static void stop() {
        MONGO.shutdownNow();
    }

    @Autowired TestRestTemplate http;
    @Autowired MongoClient mongo;
    private MongoDatabase db;
    private final ObjectId turf = new ObjectId();
    private final ObjectId other = new ObjectId();

    @BeforeEach
    void seed() {
        db = mongo.getDatabase("sportverse");
        for (String name : List.of("bookings", "venues", "partners", "slots", "users")) db.getCollection(name).drop();
        db.getCollection("venues").insertMany(List.of(
                new Document("_id", turf).append("name", "Turf").append("partnerId", "owner"),
                new Document("_id", other).append("name", "Someone else's").append("partnerId", "rival")));
        db.getCollection("partners").insertMany(List.of(
                new Document("partnerId", "owner").append("password", "pw").append("venues", List.of(turf)),
                new Document("partnerId", "rival").append("password", "pw").append("venues", List.of(other))));
    }

    private static final String SIX = "6:00PM-7:00PM";
    private static final String SEVEN = "7:00PM-8:00PM";

    @BeforeEach
    void openSlots() {
        for (ObjectId venue : List.of(turf, other)) {
            db.getCollection("slots").insertOne(new Document("venueId", venue).append("date", TODAY.toString()).append("slots", List.of(
                    new Document("slotId", SIX).append("price", 500).append("isBooked", false),
                    new Document("slotId", SEVEN).append("price", 500).append("isBooked", false))));
        }
    }

    private String has(String status, String... slots) {
        ObjectId id = new ObjectId();
        Document booking = new Document("_id", id).append("venueId", turf).append("date", TODAY.toString()).append("bookingStatus", status)
                .append("payment", new Document("status", "SUCCESS"));
        // Online-paid bookings store only the ids
        booking.append(status.equals("PAID") ? "slotIds" : "slots", status.equals("PAID") ? List.of(slots)
                : List.of(slots).stream().map(slot -> new Document("slotId", slot).append("isBooked", true)).toList());
        db.getCollection("bookings").insertOne(booking);
        return id.toString();
    }

    private void mark(String slot, boolean booked) {
        Document day = db.getCollection("slots").find(new Document("venueId", turf)).first();
        day.getList("slots", Document.class).stream().filter(s -> slot.equals(s.getString("slotId"))).forEach(s -> s.put("isBooked", booked));
        db.getCollection("slots").replaceOne(new Document("_id", day.get("_id")), day);
    }

    private List<String> booked(ObjectId venue) {
        return db.getCollection("slots").find(new Document("venueId", venue)).first().getList("slots", Document.class).stream()
                .filter(slot -> slot.getBoolean("isBooked")).map(slot -> slot.getString("slotId")).toList();
    }

    private String status(String id) {
        return db.getCollection("bookings").find(new Document("_id", new ObjectId(id))).first().getString("bookingStatus");
    }

    private int confirm(String id) {
        return http.postForEntity("/api/bookings/" + id + "/confirm", null, String.class).getStatusCode().value();
    }

    private int cancel(String id) {
        return http.exchange("/api/bookings/" + id, HttpMethod.DELETE, null, String.class).getStatusCode().value();
    }

    private ResponseEntity<String> add(String status, String slot) {
        return http.postForEntity("/api/bookings", Map.of("partnerId", "owner", "venueId", turf.toString(), "userId", "9876543210",
                "date", TODAY.toString(), "status", status, "paymentStatus", status, "slots", List.of(Map.of("slotId", slot, "price", 500))), String.class);
    }

    @Test
    void theSecondRequestForASlotCannotBeConfirmed() {
        String ravi = has("PENDING", SIX), amit = has("PENDING", SIX, SEVEN);
        assertEquals(200, confirm(ravi));
        assertEquals(409, confirm(amit));
        assertEquals("PENDING", status(amit));
        assertEquals(List.of(SIX), booked(turf));
        assertEquals(List.of(), booked(other));
    }

    @Test
    void onlyOneOfTwoConfirmationsAtTheSameMomentWins() {
        for (int round = 0; round < 25; round++) {
            seed();
            openSlots();
            String ravi = has("PENDING", SIX), amit = has("PENDING", SEVEN, SIX);
            var first = CompletableFuture.supplyAsync(() -> confirm(ravi));
            var second = CompletableFuture.supplyAsync(() -> confirm(amit));
            assertEquals(609, first.join() + second.join());
            assertEquals(1, List.of(ravi, amit).stream().filter(id -> "SUCCESS".equals(status(id))).count());
        }
    }

    @Test
    void rejectingARequestKeepsTheOwnersSlot() {
        String ravi = has("PENDING", SIX), amit = has("PENDING", SIX);
        confirm(ravi);
        assertEquals(200, cancel(amit));
        assertEquals(List.of(SIX), booked(turf));
        assertEquals(200, confirm(ravi), "the admin app confirms the owner again after rejecting a duplicate");
        assertEquals(200, cancel(ravi));
        assertEquals(List.of(), booked(turf));
    }

    @Test
    void cancellingTwiceDoesNotFreeTheNextCustomersSlot() {
        String ravi = has("PENDING", SIX), amit = has("PENDING", SIX);
        confirm(ravi);
        cancel(ravi);
        assertEquals(200, confirm(amit));
        assertEquals(200, cancel(ravi));
        assertEquals(List.of(SIX), booked(turf));
        assertEquals(400, cancel(new ObjectId().toString()));
        assertEquals(400, cancel("not-an-id"));
    }

    @Test
    void oldDoubleBookingsKeepTheSlotUntilBothAreCancelled() {
        String first = has("SUCCESS", SIX, SEVEN), second = has("CONFIRMED", SIX);
        mark(SIX, true);
        mark(SEVEN, true);
        cancel(first);
        assertEquals(List.of(SIX), booked(turf));
        cancel(second);
        assertEquals(List.of(), booked(turf));
    }

    @Test
    void aSlotWronglyShownAsFreeIsStillRefused() {
        has("PAID", SIX);
        assertEquals(409, confirm(has("PENDING", SIX)));
        assertEquals(409, add("SUCCESS", SIX).getStatusCode().value());
    }

    @Test
    void cancellingAnOnlinePaidBookingFreesItsSlot() {
        String paid = has("PAID", SIX);
        mark(SIX, true);
        cancel(paid);
        assertEquals(List.of(), booked(turf));
    }

    @Test
    void addingAConfirmedBookingTakesTheSlotButRequestsAreAlwaysSaved() {
        assertEquals(200, add("SUCCESS", SIX).getStatusCode().value());
        assertEquals(List.of(SIX), booked(turf));
        ResponseEntity<String> refused = add("SUCCESS", SIX);
        assertEquals(409, refused.getStatusCode().value());
        assertTrue(refused.getBody().contains("This slot is already booked"));
        assertEquals(1, db.getCollection("bookings").countDocuments());
        assertEquals(200, add("PENDING", SIX).getStatusCode().value());
        assertEquals(2, db.getCollection("bookings").countDocuments());
    }

    @Test
    void onlinePaymentIsRefusedBeforeMoneyIsTaken() {
        add("SUCCESS", SIX);
        assertEquals(409, http.postForEntity("/api/payments/create-order", Map.of("amount", 500, "userId", new ObjectId().toString(),
                "venueId", turf.toString(), "slotIds", List.of(SIX), "date", TODAY.toString()), String.class).getStatusCode().value());
        assertEquals(1, db.getCollection("bookings").countDocuments());
    }

    @Test
    void aRequestCanStillBeConfirmedAfterItsSlotWasRemoved() {
        db.getCollection("slots").deleteMany(new Document());
        assertEquals(200, confirm(has("PENDING", SIX)));
        assertEquals(409, confirm(has("PENDING", SIX)));
    }
}
