SELECT count(*) AS own_sessions_now FROM pg_stat_activity WHERE application_name LIKE 'embsurvey:%';
