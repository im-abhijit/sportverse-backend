package co.sportverse.sportverse_backend.dto;

import co.sportverse.sportverse_backend.entity.TimeSlot;
import com.fasterxml.jackson.annotation.JsonIgnore;

public class BookingItemResponse {
    private String id;
    private VenueResponse venue;
    private String date;
    private java.util.List<TimeSlot> slots;
    private int amount;
    private String bookingStatus;
    private String paymentStatus;
    private String paymentScreenshotUrl;
    private String userId;
    /** Set when the booking holds the customer's account id instead of a phone number. */
    @JsonIgnore
    private String accountId;
    /** The name the owner typed when adding the booking. Goes out as customerName, to the owner only. */
    @JsonIgnore
    private String enteredName;
    /** Only sent to the signed-in owner of the venue. */
    private String customerName;
    private String customerPhone;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public VenueResponse getVenue() { return venue; }
    public void setVenue(VenueResponse venue) { this.venue = venue; }
    public String getDate() { return date; }
    public void setDate(String date) { this.date = date; }
    public java.util.List<TimeSlot> getSlots() { return slots; }
    public void setSlots(java.util.List<TimeSlot> slots) { this.slots = slots; }
    public int getAmount() { return amount; }
    public void setAmount(int amount) { this.amount = amount; }
    public String getBookingStatus() { return bookingStatus; }
    public void setBookingStatus(String bookingStatus) { this.bookingStatus = bookingStatus; }
    public String getPaymentStatus() { return paymentStatus; }
    public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }
    public String getPaymentScreenshotUrl() { return paymentScreenshotUrl; }

    public void setPaymentScreenshotUrl(String paymentScreenshotUrl) {
        this.paymentScreenshotUrl = paymentScreenshotUrl;
    }

    public String getAccountId() { return accountId; }
    public void setAccountId(String accountId) { this.accountId = accountId; }
    public String getEnteredName() { return enteredName; }
    public void setEnteredName(String enteredName) { this.enteredName = enteredName; }
    public String getCustomerName() { return customerName; }
    public void setCustomerName(String customerName) { this.customerName = customerName; }
    public String getCustomerPhone() { return customerPhone; }
    public void setCustomerPhone(String customerPhone) { this.customerPhone = customerPhone; }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }
}


