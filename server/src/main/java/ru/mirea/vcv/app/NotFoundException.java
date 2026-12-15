package ru.mirea.vcv.app;

/** Запрошенный объект не найден. */
public class NotFoundException extends BusinessException {

    public NotFoundException(String what) {
        super("не найдено: " + what);
    }
}
