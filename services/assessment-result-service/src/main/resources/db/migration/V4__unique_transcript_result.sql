create unique index if not exists transcript_documents_result_uidx
    on transcript_documents (institution_id, student_id, result_version_id);
