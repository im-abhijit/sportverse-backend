package co.sportverse.sportverse_backend;

import co.sportverse.sportverse_backend.repository.VenueRepository;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Runs the whole server against an in-memory MongoDB. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingListsTest {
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
    @MockitoSpyBean VenueRepository venues;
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

    private String book(ObjectId venue, LocalDate date, String status, String payment) {
        ObjectId id = new ObjectId();
        db.getCollection("bookings").insertOne(new Document("_id", id).append("venueId", venue).append("date", date.toString())
                .append("userId", "9876543210").append("amount", 500).append("bookingStatus", status)
                .append("payment", new Document("status", payment)).append("createdAt", Instant.now()).append("updatedAt", Instant.now())
                .append("slots", List.of(new Document("slotId", "6:00PM-7:00PM").append("startTime", "6:00").append("startTimeAmPm", "PM")
                        .append("price", 500).append("isBooked", true))));
        return id.toString();
    }

    private String get(String query) {
        return http.getForObject("/api/bookings/partner/owner" + query, String.class);
    }

    private String getAs(String partner, String query) {
        String token = JsonPath.read(http.postForObject("/api/auth/partner/login", Map.of("partnerId", partner, "password", "pw"), String.class), "$.token");
        var headers = new org.springframework.http.HttpHeaders();
        headers.setBearerAuth(token);
        return http.exchange("/api/bookings/partner/owner" + query, HttpMethod.GET, new org.springframework.http.HttpEntity<>(headers), String.class).getBody();
    }

    private void bookedBy(Object userId) {
        db.getCollection("bookings").updateOne(new Document("_id", new ObjectId(book(turf, TODAY, "SUCCESS", "SUCCESS"))),
                new Document("$set", new Document("userId", userId)));
    }

    @Test
    void onlyTheOwnerSeesWhoMadeEachBooking() {
        ObjectId ravi = new ObjectId();
        db.getCollection("users").insertMany(List.of(
                new Document("_id", ravi).append("name", "Ravi Kumar").append("phone", "9811111111"),
                new Document("name", "User_2222").append("phone", "9822222222")));
        for (Object userId : List.of("9811111111", "+919811111111", ravi, ravi.toString(), "9822222222", "9833333333")) bookedBy(userId);
        List<Map<String, Object>> mine = JsonPath.read(getAs("owner", "?from=" + TODAY), "$.data");
        assertEquals(6, mine.size());
        assertEquals(4, mine.stream().filter(b -> "Ravi Kumar".equals(b.get("customerName"))).count());
        assertEquals(2, mine.stream().filter(b -> b.get("customerName") == null).count());
        assertEquals(3, mine.stream().filter(b -> "9811111111".equals(b.get("customerPhone"))).count());
        for (String reply : List.of(get("?from=" + TODAY), getAs("rival", "?from=" + TODAY))) {
            assertEquals(6, JsonPath.<Integer>read(reply, "$.data.length()"));
            assertFalse(reply.contains("Ravi"));
        }
    }

    private void add(String phone, String name, String slot) {
        var body = new java.util.HashMap<String, Object>(Map.of("partnerId", "owner", "venueId", turf.toString(), "userId", phone,
                "date", TODAY.toString(), "status", "SUCCESS", "paymentStatus", "SUCCESS", "slots", List.of(Map.of("slotId", slot, "price", 500))));
        if (name != null) body.put("customerName", name);
        assertEquals(200, http.postForEntity("/api/bookings", body, String.class).getStatusCode().value());
    }

    @Test
    void theNameTheOwnerTypedIsKeptWithTheBooking() {
        db.getCollection("users").insertOne(new Document("name", "Account Name").append("phone", "9811111111"));
        add("9811111111", "  Ravi  ", "6:00PM-7:00PM");
        add("9811111111", " ", "7:00PM-8:00PM");
        add("9822222222", null, "8:00PM-9:00PM");
        List<Object> names = JsonPath.read(getAs("owner", "?from=" + TODAY), "$.data[*].customerName");
        assertEquals(java.util.Arrays.asList(null, "Account Name", "Ravi"), names);
        assertFalse(get("?from=" + TODAY).contains("Ravi"));
        assertFalse(http.getForObject("/api/bookings/user/9811111111", String.class).contains("Ravi"));
    }

    @Test
    void cancelledBookingsLoadInPagesForTheOwner() {
        for (int i = 0; i < 40; i++) book(turf, TODAY.plusDays(2).minusDays(i / 2), "CANCELLED", "SUCCESS");
        book(turf, TODAY, "SUCCESS", "SUCCESS");
        book(other, TODAY, "CANCELLED", "SUCCESS");
        http.delete("/api/bookings/" + book(turf, TODAY, "SUCCESS", "SUCCESS") + "?reason=MOVED");
        List<Map<String, Object>> first = JsonPath.read(getAs("owner", "?status=cancelled&limit=30"), "$.data");
        assertEquals(30, first.size());
        assertEquals(TODAY.plusDays(2).toString(), first.get(0).get("date"));
        Map<String, Object> last = first.get(29);
        List<Map<String, Object>> second = JsonPath.read(getAs("owner", "?status=cancelled&limit=30&before=" + last.get("date") + "&beforeId=" + last.get("id")), "$.data");
        assertEquals(10, second.size());
        var all = new HashSet<Object>();
        first.forEach(b -> all.add(b.get("id")));
        second.forEach(b -> all.add(b.get("id")));
        assertEquals(40, all.size());
        assertTrue(first.stream().allMatch(b -> "CANCELLED".equals(b.get("bookingStatus"))));
        assertEquals(401, http.getForEntity("/api/bookings/partner/owner?status=cancelled", String.class).getStatusCode().value());
        assertFalse(getAs("rival", "?status=cancelled").contains("\"data\":["));
        assertEquals(400, http.getForEntity("/api/bookings/partner/owner?status=lost", String.class).getStatusCode().value());
    }

    private List<String> ids(String query) {
        return JsonPath.read(get(query), "$.data[*].id");
    }

    @Test
    void eightHundredBookingsNeedOneVenueLookup() {
        for (int i = 0; i < 800; i++) book(turf, TODAY.minusDays(i / 3), "SUCCESS", "SUCCESS");
        clearInvocations(venues);
        long start = System.nanoTime();
        String all = get("");
        System.out.println("800 bookings in " + (System.nanoTime() - start) / 1_000_000 + " ms");
        assertEquals(800, JsonPath.<Integer>read(all, "$.data.length()"));
        assertEquals("Turf", JsonPath.read(all, "$.data[799].venue.name"));
        assertEquals("6:00PM-7:00PM", JsonPath.read(all, "$.data[0].slots[0].slotId"));
        assertEquals("9876543210", JsonPath.read(all, "$.data[0].userId"));
        assertEquals("SUCCESS", JsonPath.read(all, "$.data[0].paymentStatus"));
        verify(venues, times(1)).findByIds(any());
        verify(venues, never()).findById(any());
    }

    @Test
    void pagesCoverEveryOlderBookingExactlyOnce() {
        List<String> expected = new ArrayList<>();
        for (int i = 1; i <= 70; i++) expected.add(book(turf, TODAY.minusDays(1 + i / 20), "SUCCESS", "SUCCESS"));
        book(turf, TODAY, "SUCCESS", "SUCCESS");
        book(turf, TODAY.minusDays(2), "CANCELLED", "SUCCESS");
        book(other, TODAY.minusDays(2), "SUCCESS", "SUCCESS");
        List<String> seen = new ArrayList<>();
        String next = "?before=" + TODAY + "&limit=30";
        List<Integer> sizes = new ArrayList<>();
        while (next != null) {
            List<Map<String, Object>> page = JsonPath.read(get(next), "$.data");
            page.forEach(b -> seen.add((String) b.get("id")));
            sizes.add(page.size());
            Map<String, Object> last = page.isEmpty() ? null : page.get(page.size() - 1);
            next = page.size() < 30 ? null : "?before=" + last.get("date") + "&beforeId=" + last.get("id") + "&limit=30";
        }
        assertEquals(List.of(30, 30, 10), sizes);
        assertEquals(70, new HashSet<>(seen).size());
        assertEquals(new HashSet<>(expected), new HashSet<>(seen));
    }

    @Test
    void recentListKeepsOldRequestsButNotOldBookings() {
        String upcoming = book(turf, TODAY.plusDays(1), "CONFIRMED", "SUCCESS");
        String oldRequest = book(turf, TODAY.minusDays(90), "PENDING", "PENDING");
        book(turf, TODAY.minusDays(90), "SUCCESS", "SUCCESS");
        book(turf, TODAY.plusDays(1), "CANCELLED", "SUCCESS");
        assertEquals(new HashSet<>(List.of(upcoming, oldRequest)), new HashSet<>(ids("?from=" + TODAY)));
    }

    @Test
    void badPagingValuesAreRejected() {
        for (String query : List.of("?from=yesterday", "?before=2026-12-27&beforeId=x", "?from=2026-12-01&before=2026-12-02")) {
            assertEquals(400, http.getForEntity("/api/bookings/partner/owner" + query, String.class).getStatusCode().value(), query);
        }
        assertEquals(List.of(), ids("?before=2026-12-27&limit=-5"));
        assertEquals("[]", JsonPath.read(http.getForObject("/api/bookings/partner/nobody", String.class), "$.data").toString());
    }

    @Test
    void oldBookingsWithOnlySlotIdsStillShowTheirTimes() {
        db.getCollection("slots").insertOne(new Document("venueId", turf).append("date", TODAY.toString()).append("slots", List.of(
                new Document("slotId", "a").append("startTime", "6:00").append("price", 700), new Document("slotId", "b").append("startTime", "7:00").append("price", 700))));
        db.getCollection("bookings").insertOne(new Document("venueId", turf).append("date", TODAY.toString()).append("userId", new ObjectId())
                .append("slotIds", List.of("b")).append("amount", 700).append("bookingStatus", "PAID").append("createdAt", Instant.now()));
        String body = get("");
        assertEquals(List.of("b"), JsonPath.read(body, "$.data[0].slots[*].slotId"));
        assertNull(JsonPath.read(body, "$.data[0].userId"));
    }

    @Test
    void cancellationsCountForTheSignedInOwnerOnly() {
        String kept = book(turf, TODAY, "SUCCESS", "SUCCESS");
        String moved = book(turf, TODAY, "SUCCESS", "SUCCESS");
        String lost = book(turf, TODAY, "SUCCESS", "SUCCESS");
        String request = book(turf, TODAY, "PENDING", "PENDING");
        book(other, TODAY, "CANCELLED", "SUCCESS");
        http.delete("/api/bookings/" + moved + "?reason=MOVED");
        http.delete("/api/bookings/" + lost);
        http.delete("/api/bookings/" + request);
        assertEquals(List.of(kept), ids(""));
        String token = JsonPath.read(http.postForObject("/api/auth/partner/login", Map.of("partnerId", "owner", "password", "pw"), String.class), "$.token");
        var headers = new org.springframework.http.HttpHeaders();
        headers.setBearerAuth(token);
        String body = http.exchange("/api/partners/me/cancellations", HttpMethod.GET, new org.springframework.http.HttpEntity<>(headers), String.class).getBody();
        assertEquals(1, JsonPath.<Integer>read(body, "$.data.count"));
        assertEquals(500, JsonPath.<Integer>read(body, "$.data.amount"));
    }
}
