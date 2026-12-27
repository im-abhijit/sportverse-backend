package co.sportverse.sportverse_backend.repository;

import com.mongodb.MongoClientSettings;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CancelledSinceTest {
    @Test
    void onlyConfirmedBookingsThatWereNotMoved() {
        BsonDocument query = BookingRepository.cancelledSince(List.of("65f000000000000000000001"), Instant.EPOCH)
                .toBsonDocument(BsonDocument.class, MongoClientSettings.getDefaultCodecRegistry());
        String json = query.toJson();
        assertTrue(json.contains("\"bookingStatus\": \"CANCELLED\""), json);
        assertTrue(json.contains("\"payment.status\": \"SUCCESS\""), json);
        assertTrue(json.contains("\"cancelReason\": {\"$ne\": \"MOVED\"}"), json);
        assertTrue(json.contains("\"updatedAt\": {\"$gte\": {\"$date\""), json);
        assertTrue(json.contains("{\"$oid\": \"65f000000000000000000001\"}"), json);
    }
}
