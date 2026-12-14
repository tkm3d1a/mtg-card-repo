package com.tkforgeworks.cardworks.reference.tcgcsv;

/** tcgcsv could not be reached or answered with something unusable. */
public class TcgcsvException extends RuntimeException {

    public TcgcsvException(String message) {
        super(message);
    }

    public TcgcsvException(String message, Throwable cause) {
        super(message, cause);
    }
}
