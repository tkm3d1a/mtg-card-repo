package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.math.BigDecimal;
import java.util.UUID;

import com.tkforgeworks.cardworks.common.Finish;

/** One {@code price_snapshot} row to write: amount is USD, already rounded to cents. */
public record PriceSnapshotRow(UUID printingId, Finish finish, BigDecimal amount) {
}
