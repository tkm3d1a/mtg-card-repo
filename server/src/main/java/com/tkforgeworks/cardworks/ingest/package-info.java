/**
 * Ingest module: the single resolve → confirm → commit pipeline shared by camera,
 * manual and CSV paths ({@code scan_session}, {@code ingest_event}).
 *
 * <p>Resolve is read-only with respect to the collection (it only writes the audit
 * {@code ingest_event}); commit creates {@code card_copy} rows through the collection
 * module's public service.
 */
package com.tkforgeworks.cardworks.ingest;
