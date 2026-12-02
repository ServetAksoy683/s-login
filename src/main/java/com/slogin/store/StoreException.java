package com.slogin.store;

/** API hatalari: HTTP durum kodu + makinece okunabilir kod + Turkce mesaj. */
public class StoreException extends Exception {

    private final int status;
    private final String code;

    public StoreException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
