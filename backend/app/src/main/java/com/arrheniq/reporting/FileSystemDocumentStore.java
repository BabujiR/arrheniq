package com.arrheniq.reporting;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Write-once files under a directory (tests): a key is written once ({@code CREATE_NEW}) and made read-only. Not
 * for production, where the object store's Object Lock gives the guarantee below the application.
 */
final class FileSystemDocumentStore implements DocumentStore {

    private final Path root;

    FileSystemDocumentStore(Path root) {
        this.root = root;
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new UncheckedIOException("can't create the document directory " + root, e);
        }
    }

    @Override
    public void put(String key, byte[] content, String contentType, byte[] sha256) {
        Path file = file(key);
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            if (!file.toFile().setReadOnly()) {
                throw new IOException("can't make " + file + " read-only");
            }
        } catch (FileAlreadyExistsException e) {
            throw new IllegalStateException("ARQ-RPT-003: document " + key + " already exists", e);
        } catch (IOException e) {
            throw new UncheckedIOException("can't store document " + key, e);
        }
    }

    @Override
    public byte[] get(String key) {
        try {
            return Files.readAllBytes(file(key));
        } catch (IOException e) {
            throw new UncheckedIOException("can't read document " + key, e);
        }
    }

    private Path file(String key) {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("invalid document key " + key);
        }
        return file;
    }
}
