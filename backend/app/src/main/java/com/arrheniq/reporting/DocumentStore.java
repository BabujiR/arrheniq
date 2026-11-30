package com.arrheniq.reporting;

/**
 * Write-once storage of generated documents (ADR 0020): an object is written once under its key, with its SHA-256
 * (verified by the store on upload where it can), and never overwritten or deleted by the application.
 */
public interface DocumentStore {

    /** Stores {@code content} under {@code key}; fails if the key exists. */
    void put(String key, byte[] content, String contentType, byte[] sha256);

    /** The stored bytes of {@code key}. */
    byte[] get(String key);
}
