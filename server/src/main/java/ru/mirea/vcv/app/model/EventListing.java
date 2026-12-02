package ru.mirea.vcv.app.model;

import java.util.Objects;
import ru.mirea.vcv.oop.event.Event;

/**
 * Сведения о мероприятии, нужные платформе, но не алгоритмам: площадка, цена и ссылка
 * на запись. Объект предметной области {@link Event} при этом не меняется.
 */
public final class EventListing {

    private final Event event;
    private final Venue venue;
    private final long priceKop;
    private final String recordingUrl;

    public EventListing(Event event, Venue venue, long priceKop, String recordingUrl) {
        if (priceKop < 0) {
            throw new IllegalArgumentException("Цена билета не может быть отрицательной");
        }
        this.event = Objects.requireNonNull(event);
        this.venue = Objects.requireNonNull(venue);
        this.priceKop = priceKop;
        this.recordingUrl = Objects.requireNonNull(recordingUrl);
    }

    public Event getEvent() {
        return event;
    }

    public Venue getVenue() {
        return venue;
    }

    public long getPriceKop() {
        return priceKop;
    }

    public String getRecordingUrl() {
        return recordingUrl;
    }
}
