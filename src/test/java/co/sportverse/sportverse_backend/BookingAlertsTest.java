package co.sportverse.sportverse_backend;

import com.jayway.jsonpath.JsonPath;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import com.sun.net.httpserver.HttpServer;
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
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the whole server against an in-memory MongoDB and a stand-in for Google. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingAlertsTest {
    private static final MongoServer MONGO = new MongoServer(new MemoryBackend().version(new MongoVersion() {
        @Override public List<Integer> getVersionArray() { return List.of(4, 2, 0, 0); }
        @Override public int getWireVersion() { return 8; }
    }));
    private static final String ADDRESS = MONGO.bindAndGetConnectionString();
    private static final List<String> SENT = Collections.synchronizedList(new ArrayList<>());
    private static volatile boolean googleDown;
    private static final HttpServer GOOGLE = google();

    private static HttpServer google() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                int code = 200;
                String reply = "{}";
                if (googleDown) {
                    code = 503;
                } else if (exchange.getRequestURI().getPath().endsWith("/token")) {
                    code = "Google".equals(exchange.getRequestHeaders().getFirst("Metadata-Flavor")) ? 200 : 403;
                    reply = "{\"access_token\":\"server-token\",\"expires_in\":3600}";
                } else if (!exchange.getRequestURI().getPath().equals("/v1/projects/test-project/messages:send")
                        || !"Bearer server-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    code = 401;
                } else if (body.contains("uninstalled")) {
                    code = 404;
                    reply = "{\"error\":{\"details\":[{\"errorCode\":\"UNREGISTERED\"}]}}";
                } else {
                    SENT.add(body);
                }
                exchange.sendResponseHeaders(code, reply.length());
                exchange.getResponseBody().write(reply.getBytes(StandardCharsets.UTF_8));
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("mongo.connection-string", () -> ADDRESS);
        for (String name : List.of("twilio.account.sid", "twilio.auth.token", "twilio.verification.service.sid", "razorpay.key_id",
                "razorpay.key_secret", "imagekit.url_endpoint", "imagekit.public_key", "imagekit.private_key")) {
            registry.add(name, () -> "test");
        }
        registry.add("PARTNER_TOKEN_SECRET", () -> "test-only-secret-test-only-secret");
        registry.add("FIREBASE_PROJECT_ID", () -> "test-project");
        registry.add("firebase.fcm-url", () -> "http://127.0.0.1:" + GOOGLE.getAddress().getPort());
        registry.add("firebase.metadata-url", () -> "http://127.0.0.1:" + GOOGLE.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        GOOGLE.stop(0);
        MONGO.shutdownNow();
    }

    @Autowired TestRestTemplate http;
    @Autowired MongoClient mongo;
    private MongoDatabase db;
    private final ObjectId turf = new ObjectId();

    @BeforeEach
    void seed() {
        SENT.clear();
        googleDown = false;
        db = mongo.getDatabase("sportverse");
        for (String name : List.of("bookings", "venues", "partners", "slots")) db.getCollection(name).drop();
        db.getCollection("venues").insertOne(new Document("_id", turf).append("name", "Turf").append("partnerId", "owner"));
        for (String id : List.of("owner", "rival")) {
            db.getCollection("partners").insertOne(new Document("partnerId", id).append("password", "pw").append("venues", List.of(turf)));
        }
    }

    private int addDevice(String partner, String device) {
        String token = JsonPath.read(http.postForObject("/api/auth/partner/login", Map.of("partnerId", partner, "password", "pw"), String.class), "$.token");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return http.postForEntity("/api/partners/me/devices", new HttpEntity<>(Map.of("token", device), headers), String.class).getStatusCode().value();
    }

    private String book(String status, String payment) {
        Map<String, Object> body = new HashMap<>(Map.of("partnerId", "owner", "venueId", turf.toString(), "userId", "9876543210", "date", "2026-12-30",
                "slots", List.of(Map.of("slotId", "6:00PM-7:00PM", "price", 500), Map.of("slotId", "7:00PM-8:00PM", "price", 500))));
        if (status != null) body.put("status", status);
        if (payment != null) body.put("paymentStatus", payment);
        var reply = http.postForEntity("/api/bookings", body, String.class);
        assertTrue(reply.getStatusCode().is2xxSuccessful(), reply.getBody());
        return JsonPath.read(reply.getBody(), "$.data");
    }

    private List<String> devices(String partner) {
        return db.getCollection("partners").find(new Document("partnerId", partner)).first().getList("fcmTokens", String.class, List.of());
    }

    @Test
    void aRequestAlertsEverySignedInPhone() {
        assertEquals(200, addDevice("owner", "phone1"));
        addDevice("owner", "phone1");
        addDevice("owner", "phone2");
        String id = book("PENDING", "PENDING");
        assertEquals(2, SENT.size());
        assertEquals("HIGH", JsonPath.read(SENT.get(0), "$.message.android.priority"));
        Map<String, String> data = JsonPath.read(SENT.get(0), "$.message.data");
        assertEquals(Map.of("type", "booking_request", "partnerId", "owner", "bookingId", id, "venueName", "Turf",
                "date", "2026-12-30", "slotIds", "6:00PM-7:00PM,7:00PM-8:00PM"), data);
        book(null, null);
        assertEquals(4, SENT.size());
    }

    @Test
    void confirmedBookingsStaySilent() {
        addDevice("owner", "phone1");
        book("SUCCESS", "SUCCESS");
        assertEquals(List.of(), SENT);
    }

    @Test
    void aPhoneFollowsTheLastPartnerWhoSignedIn() {
        addDevice("owner", "phone1");
        addDevice("rival", "phone1");
        assertEquals(List.of(), devices("owner"));
        assertEquals(List.of("phone1"), devices("rival"));
    }

    @Test
    void uninstalledPhonesAreForgotten() {
        addDevice("owner", "uninstalled");
        addDevice("owner", "phone1");
        book("PENDING", "PENDING");
        assertEquals(1, SENT.size());
        assertEquals(List.of("phone1"), devices("owner"));
    }

    @Test
    void bookingStillWorksWhenGoogleIsDown() {
        addDevice("owner", "phone1");
        googleDown = true;
        assertNotNull(book("PENDING", "PENDING"));
        assertEquals(List.of("phone1"), devices("owner"));
    }

    @Test
    void registeringNeedsSignIn() {
        assertEquals(401, http.postForEntity("/api/partners/me/devices", Map.of("token", "spy"), String.class).getStatusCode().value());
        assertEquals(400, addDevice("owner", " "));
    }
}
