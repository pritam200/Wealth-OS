package com.marketai.statement.service;

import com.marketai.statement.domain.Statement;

import java.util.List;

/** Passwords worth trying on a locked PDF, in order, without the user typing anything. */
public interface PdfPasswordSource {
    List<String> candidates(Long userId, Statement statement, String senderOrNull);
}
