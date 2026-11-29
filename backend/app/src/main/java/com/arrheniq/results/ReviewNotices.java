package com.arrheniq.results;

import com.arrheniq.kernel.esign.ApprovalLevel;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.notification.Notice;
import com.arrheniq.notification.Notifications;
import com.arrheniq.study.StudySummary;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Review notifications (S4.5): results waiting for level-1 review or final approval go to the reviewers or
 * approvers at the site (once per time point, stage and day; not to the user who caused it); rejected and reopened
 * results go back to their analyst. Runs in the caller's transaction.
 */
@Component
class ReviewNotices {

    private final ResultRules rules;
    private final Notifications notifications;

    ReviewNotices(ResultRules rules, Notifications notifications) {
        this.rules = rules;
        this.notifications = notifications;
    }

    /** Results of the time point wait for review ({@code finalStage}: for final approval). */
    void reviewersOf(StudySummary s, UUID timepointId, String label, boolean finalStage) {
        boolean l1 = rules.approvalLevel(s.siteId()) == ApprovalLevel.DOUBLE && !finalStage;
        String kind = l1 ? "REVIEW_L1" : "REVIEW_FINAL";
        Notice.Builder notice = new Notice.Builder(kind, kind + ":" + timepointId + ":" + rules.today(s.siteId()),
                (l1 ? "Results to review: " : "Results to approve: ") + s.studyCode() + " " + label,
                s.productCode() + " lot " + s.lotNumber() + " · " + s.conditionLabel(), "/results/" + timepointId);
        UUID me = CurrentUserHolder.require().userId();
        for (UUID user : rules.holders(l1 ? "result.approve.l1" : "result.approve.final", s.siteId())) {
            if (!user.equals(me)) {
                notifications.raise(notice.to(user));
            }
        }
    }

    /** A result went back to its analyst: {@code kind} RESULT_REJECTED or RESULT_REOPENED. */
    void analystOf(StudySummary s, UUID timepointId, String label, UUID resultId, String testName, UUID analyst,
                   String kind, String reason, long event) {
        String what = kind.equals("RESULT_REJECTED") ? "Rejected: " : "Reopened: ";
        notifications.raise(new Notice(analyst, kind, kind + ":" + resultId + ":" + event,
                what + s.studyCode() + " " + label + " " + testName, reason, "/results/" + timepointId));
    }
}
