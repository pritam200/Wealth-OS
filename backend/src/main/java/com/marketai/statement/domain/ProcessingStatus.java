package com.marketai.statement.domain;

/**
 * Where a statement is in being read. RECEIVED: stored, not read yet. LOCKED: a password-protected
 * PDF nobody has opened. PROCESSING: being read now. PROCESSED: read in full. PARTIAL: read, but
 * some rows could not be. FAILED: nothing could be taken from it.
 */
public enum ProcessingStatus { RECEIVED, LOCKED, PROCESSING, PROCESSED, PARTIAL, FAILED }
