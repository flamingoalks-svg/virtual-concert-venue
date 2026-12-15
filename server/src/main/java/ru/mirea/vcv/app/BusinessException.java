package ru.mirea.vcv.app;

/** Отказ в выполнении операции по правилам предметной области; сообщение показывается пользователю. */
public class BusinessException extends RuntimeException {

    public BusinessException(String message) {
        super(message);
    }
}
