package com.marketai.learning;

/** A learned item is never deleted by learning: revoking it stops it applying and keeps the audit trail. */
public enum LearningStatus { ACTIVE, REVOKED }
