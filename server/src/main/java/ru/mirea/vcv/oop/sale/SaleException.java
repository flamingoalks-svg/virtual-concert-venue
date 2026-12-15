package ru.mirea.vcv.oop.sale;

/** Отказ в продаже или оплате билета; сообщение показывается покупателю. */
public class SaleException extends RuntimeException {

    public SaleException(String message) {
        super(message);
    }
}
