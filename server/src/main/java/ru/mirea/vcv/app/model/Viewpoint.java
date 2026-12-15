package ru.mirea.vcv.app.model;

/** Точка обзора площадки: панорама и координаты точки съёмки в метрах. */
public final class Viewpoint {

    private final long id;
    private final String title;
    private final String panoramaFile;
    private final int order;
    private final float x;
    private final float y;
    private final float z;

    public Viewpoint(long id, String title, String panoramaFile, int order, float x, float y, float z) {
        this.id = id;
        this.title = title;
        this.panoramaFile = panoramaFile;
        this.order = order;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getPanoramaFile() {
        return panoramaFile;
    }

    public int getOrder() {
        return order;
    }

    public float getX() {
        return x;
    }

    public float getY() {
        return y;
    }

    public float getZ() {
        return z;
    }
}
