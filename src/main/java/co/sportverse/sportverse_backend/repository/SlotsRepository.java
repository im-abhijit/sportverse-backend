package co.sportverse.sportverse_backend.repository;

import co.sportverse.sportverse_backend.entity.VenueSlots;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.UpdateOptions;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.elemMatch;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.not;
import static com.mongodb.client.model.Updates.set;

@Component
public class SlotsRepository {

    private final MongoCollection<Document> slotsCollection;

    @Autowired
    public SlotsRepository(MongoClient mongoClient) {
        MongoDatabase database = mongoClient.getDatabase("sportverse");
        this.slotsCollection = database.getCollection("slots");
    }

    public VenueSlots save(VenueSlots venueSlots) {
        if (venueSlots.getCreatedAt() == null) {
            venueSlots.setCreatedAt(LocalDateTime.now());
        }
        Document doc = venueSlots.toDocument();
        slotsCollection.insertOne(doc);
        venueSlots.setId(doc.getObjectId("_id").toString());
        return venueSlots;
    }

    public VenueSlots findByVenueIdAndDate(String venueId, String date) {
        Bson filter = and(eq("venueId", new org.bson.types.ObjectId(venueId)), eq("date", date));
        return VenueSlots.fromDocument(slotsCollection.find(filter).first());
    }

    /**
     * Marks the slots as booked unless one of them already is. MongoDB does the check and the change as one step,
     * so of two requests arriving together only one can win. Returns false when a slot was already booked.
     */
    public boolean claimSlots(String venueId, String date, List<String> slotIds) {
        Document day = slotsCollection.find(day(venueId, date)).first();
        if (day == null || slotIds.isEmpty()) return true;
        Bson free = and(eq("_id", day.getObjectId("_id")), hasAny(slotIds), not(hasBooked(slotIds)));
        if (slotsCollection.updateOne(free, set("slots.$[slot].isBooked", true), only(slotIds)).getMatchedCount() > 0) return true;
        // Nothing changed: either a slot is taken, or the owner has since removed these slots from the day.
        return slotsCollection.find(and(eq("_id", day.getObjectId("_id")), hasBooked(slotIds))).first() == null;
    }

    public boolean isAnyBooked(String venueId, String date, List<String> slotIds) {
        return slotsCollection.find(and(day(venueId, date), hasBooked(slotIds))).first() != null;
    }

    public void markSlotsBooked(String venueId, String date, List<String> slotIds) {
        setBooked(venueId, date, slotIds, true);
    }

    public void markSlotsBooked(ClientSession session, String venueId, String date, List<String> slotIds) {
        if (slotIds == null || slotIds.isEmpty()) return;
        slotsCollection.updateOne(session, and(day(venueId, date), hasAny(slotIds)), set("slots.$[slot].isBooked", true), only(slotIds));
    }

    public void markSlotsFree(String venueId, String date, List<String> slotIds) {
        setBooked(venueId, date, slotIds, false);
    }

    private void setBooked(String venueId, String date, List<String> slotIds, boolean booked) {
        if (slotIds == null || slotIds.isEmpty()) return;
        slotsCollection.updateOne(and(day(venueId, date), hasAny(slotIds)), set("slots.$[slot].isBooked", booked), only(slotIds));
    }

    private static Bson day(String venueId, String date) {
        return and(eq("venueId", new ObjectId(venueId)), eq("date", date));
    }

    private static Bson hasAny(List<String> slotIds) {
        return in("slots.slotId", slotIds);
    }

    private static Bson hasBooked(List<String> slotIds) {
        return elemMatch("slots", and(in("slotId", slotIds), eq("isBooked", true)));
    }

    private static UpdateOptions only(List<String> slotIds) {
        return new UpdateOptions().arrayFilters(List.of(in("slot.slotId", slotIds)));
    }

    public VenueSlots updateSlots(VenueSlots venueSlots) {
        Bson filter = and(eq("venueId", new org.bson.types.ObjectId(venueSlots.getVenueId())), eq("date", venueSlots.getDate()));
        Document doc = venueSlots.toDocument();
        slotsCollection.replaceOne(filter, doc);
        return venueSlots;
    }

    public boolean deleteSlot(String venueId, String date, String slotId) {
        Bson filter = and(eq("venueId", new org.bson.types.ObjectId(venueId)), eq("date", date));
        Document doc = slotsCollection.find(filter).first();
        if (doc == null) {
            return false;
        }
        java.util.List<Document> slotDocs = (java.util.List<Document>) doc.get("slots");
        if (slotDocs == null || slotDocs.isEmpty()) {
            return false;
        }
        boolean found = false;
        java.util.List<Document> updatedSlots = new java.util.ArrayList<>();
        for (Document slotDoc : slotDocs) {
            String sid = slotDoc.getString("slotId");
            if (sid != null && sid.equals(slotId)) {
                found = true;
                // Skip this slot (don't add it to updatedSlots)
            } else {
                updatedSlots.add(slotDoc);
            }
        }
        if (found) {
            doc.put("slots", updatedSlots);
            slotsCollection.replaceOne(filter, doc);
            return true;
        }
        return false;
    }
}


