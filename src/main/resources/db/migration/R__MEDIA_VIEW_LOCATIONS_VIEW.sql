-- Public, anonymized view of where titles are watched from, read by the public Grafana dashboard
-- "LocalMovies streams" through the grafana_public role (SELECT on this view only; created outside
-- the app, see docker/kubernetes/postgres-cloudnative/grafana-public-role.sql).
-- Deliberately excludes client_ip, user names and the raw user agent.
-- Repeatable migration: Flyway re-runs it whenever this file changes.
CREATE OR REPLACE VIEW media_view_locations AS
SELECT 'Account ' || mu.id                                       AS account,
       COALESCE(NULLIF(m.title, ''),
                regexp_replace(mf.file_name, '\.[^.]+$', ''))    AS title,
       mv.city,
       mv.region,
       mv.country,
       round(mv.latitude::numeric, 2)                            AS latitude,
       round(mv.longitude::numeric, 2)                           AS longitude,
       CASE
           WHEN mv.user_agent IS NULL                    THEN NULL
           WHEN mv.user_agent ILIKE 'okhttp%'
             OR mv.user_agent ILIKE '%Dalvik%'           THEN 'Android app'
           WHEN mv.user_agent ILIKE '%CrKey%'            THEN 'Chromecast'
           WHEN mv.user_agent ILIKE '%iPhone%'
             OR mv.user_agent ILIKE '%iPad%'             THEN 'iOS browser'
           WHEN mv.user_agent ILIKE '%Android%'          THEN 'Android browser'
           WHEN mv.user_agent ILIKE '%Windows%'          THEN 'Windows browser'
           WHEN mv.user_agent ILIKE '%Macintosh%'        THEN 'Mac browser'
           WHEN mv.user_agent ILIKE '%Linux%'            THEN 'Linux browser'
           ELSE 'Other'
       END                                                       AS device,
       mv.created                                                AS first_watched,
       mv.updated                                                AS last_watched,
       mv.position                                               AS position_seconds,
       mv.duration                                               AS duration_seconds
FROM media_view mv
         JOIN media_user mu ON mu.id = mv.media_user_id
         JOIN media_file mf ON mf.id = mv.media_file_id
         LEFT JOIN media m ON m.id = mf.media_id;

DO
$$
    BEGIN
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'grafana_public') THEN
            GRANT USAGE ON SCHEMA public TO grafana_public;
            GRANT SELECT ON media_view_locations TO grafana_public;
        END IF;
    END
$$;
