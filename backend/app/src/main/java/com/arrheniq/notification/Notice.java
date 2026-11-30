package com.arrheniq.notification;

import java.util.UUID;

/**
 * A notification to raise for one user. {@code dedupeKey}: raised once per user and key (e.g.
 * {@code PULL_DUE:<time point>:<pull date>}). {@code link}: an app path such as {@code /studies/<id>}.
 */
public record Notice(UUID userId, String kind, String dedupeKey, String title, String detail, String link) {

    /** The same notice for several users. */
    public record Builder(String kind, String dedupeKey, String title, String detail, String link) {

        public Notice to(UUID userId) {
            return new Notice(userId, kind, dedupeKey, title, detail, link);
        }
    }
}
