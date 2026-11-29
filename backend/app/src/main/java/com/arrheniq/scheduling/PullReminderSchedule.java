package com.arrheniq.scheduling;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the pull reminders every hour (sites are in different time zones; each reminder is raised once, so running
 * often only means a new day is noticed early). Off with {@code arrheniq.notifications.scheduler.enabled=false}
 * (the integration tests run the job themselves with a chosen date).
 */
@Configuration
@EnableScheduling
class PullReminderSchedule {

    private final PullReminders reminders;
    private final boolean enabled;

    PullReminderSchedule(PullReminders reminders,
                         @Value("${arrheniq.notifications.scheduler.enabled:true}") boolean enabled) {
        this.reminders = reminders;
        this.enabled = enabled;
    }

    @Scheduled(cron = "${arrheniq.notifications.cron:0 7 * * * *}")
    void hourly() {
        if (enabled) {
            reminders.runAll();
        }
    }
}
