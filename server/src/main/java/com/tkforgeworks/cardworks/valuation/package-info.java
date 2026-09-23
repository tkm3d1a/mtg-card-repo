/**
 * Valuation module: the derived daily {@code collection_valuation} rollup, windows and
 * top movers.
 *
 * <p>Rebuildable at any time from copies + price snapshots. The nightly job asserts
 * {@code Δtotal = flow_in + market_change − flow_out}.
 */
package com.tkforgeworks.cardworks.valuation;
