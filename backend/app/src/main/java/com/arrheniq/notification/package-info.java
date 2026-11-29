/**
 * Notifications: reminders and notices for one user, shown in the app (the bell) and sent as a daily email
 * summary (URS-SCH-006). Other modules raise them through {@link com.arrheniq.notification.Notifications}; this
 * module knows nothing about what they are about.
 */
@org.jspecify.annotations.NullMarked
@org.springframework.modulith.ApplicationModule(displayName = "Notifications")
package com.arrheniq.notification;
