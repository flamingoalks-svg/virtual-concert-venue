package ru.mirea.vcv.app.model;

import java.util.Collections;
import java.util.List;

/** Площадка — шаблон виртуального зала с упорядоченным набором точек обзора. */
public final class Venue {

    private final long id;
    private final long organizerId;
    private final String title;
    private final List<Viewpoint> viewpoints;

    public Venue(long id, long organizerId, String title, List<Viewpoint> viewpoints) {
        this.id = id;
        this.organizerId = organizerId;
        this.title = title;
        this.viewpoints = Collections.unmodifiableList(viewpoints);
    }

    public long getId() {
        return id;
    }

    public long getOrganizerId() {
        return organizerId;
    }

    public String getTitle() {
        return title;
    }

    public List<Viewpoint> getViewpoints() {
        return viewpoints;
    }

    /** Первая точка обзора, в которую попадает вошедший зритель. */
    public Viewpoint firstViewpoint() {
        return viewpoints.get(0);
    }

    public boolean hasViewpoint(long viewpointId) {
        for (Viewpoint v : viewpoints) {
            if (v.getId() == viewpointId) {
                return true;
            }
        }
        return false;
    }
}
