package ru.mirea.vcv.app.model;

import java.util.Objects;
import ru.mirea.vcv.oop.event.Event;

/**
 * Сведения о мероприятии, нужные платформе, но не алгоритмам: площадка, цена, запись
 * выступления и её звуковая дорожка. Объект предметной области {@link Event} при этом
 * не меняется. Запись и дорожку организатор может заменить до начала показа.
 */
public final class EventListing {

    private final Event event;
    private final Venue venue;
    private final long priceKop;
    private volatile String recordingUrl;
    private volatile String audioUrl;

    public EventListing(Event event, Venue venue, long priceKop, String recordingUrl) {
        this(event, venue, priceKop, recordingUrl, null);
    }

    public EventListing(Event event, Venue venue, long priceKop, String recordingUrl, String audioUrl) {
        if (priceKop < 0) {
            throw new IllegalArgumentException("Цена билета не может быть отрицательной");
        }
        this.event = Objects.requireNonNull(event);
        this.venue = Objects.requireNonNull(venue);
        this.priceKop = priceKop;
        this.recordingUrl = Objects.requireNonNull(recordingUrl);
        this.audioUrl = audioUrl;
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

    /** Звуковая дорожка показа; null — у записи нет отдельной дорожки, звучит само видео. */
    public String getAudioUrl() {
        return audioUrl;
    }

    void setMedia(String recordingUrl, String audioUrl) {
        this.recordingUrl = Objects.requireNonNull(recordingUrl);
        this.audioUrl = audioUrl;
    }

    /** Замена записи или дорожки; вызывается платформой после записи в базу. */
    public static void replaceMedia(EventListing l, String recordingUrl, String audioUrl) {
        l.setMedia(recordingUrl, audioUrl);
    }
}
