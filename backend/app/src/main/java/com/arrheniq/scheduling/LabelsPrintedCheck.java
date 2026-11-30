package com.arrheniq.scheduling;

import com.arrheniq.study.LabelsPrinted;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Answers the study module whether any labels were printed for a study (URS-LBL-004). */
@Component
class LabelsPrintedCheck implements LabelsPrinted {

    private final JdbcClient jdbc;

    LabelsPrintedCheck(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean anyPrinted(UUID studyId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM app.label_print_job WHERE study_id = ? AND deleted_at IS NULL)
                """)
            .param(studyId).query(Boolean.class).single();
    }
}
