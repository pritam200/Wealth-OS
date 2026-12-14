package com.marketai.learning;

/** Something the importer has learned or forgotten changed: the queue is read again under the new rules. */
public record LearningChanged(Long userId, String what) { }
