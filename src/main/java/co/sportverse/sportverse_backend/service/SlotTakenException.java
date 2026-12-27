package co.sportverse.sportverse_backend.service;

public class SlotTakenException extends RuntimeException {
    public SlotTakenException() {
        super("This slot is already booked");
    }
}
