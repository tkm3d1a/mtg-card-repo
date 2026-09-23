package com.tkforgeworks.cardworks.ingest;

/**
 * How the user confirmed a resolved event at commit. {@code USER_PICKED} and
 * {@code USER_CORRECTED} are labeled examples of the pipeline being wrong.
 */
public enum ConfirmMode {
    AUTO,
    USER_PICKED,
    USER_CORRECTED
}
