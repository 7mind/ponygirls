-- U7c reading c2 (counts only; no owner is named): the owners of live sources by what decides whether a claim asks
-- them (Database.scala:484-489, ClaimOrder.scala:107-112): the user's row is enabled, and indexing is on for the
-- owner in the service 'chronicle' (the administrator's override, else the user's choice, else the deployment's
-- default, which is in the configuration and not in the database:
-- shared/service-auth/src/main/scala/ponygirls/auth/IndexingPreferences.scala:72-76).
-- Answers the outline's point 2: how many owners no claim asks, and how many live and published sources they hold.
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       u.enabled AS user_enabled,
       CASE WHEN p.owner_key IS NULL THEN 'no row: the default'
            WHEN coalesce(p.admin_override, p.user_choice) IS NULL THEN 'inherit: the default'
            WHEN coalesce(p.admin_override, p.user_choice) THEN 'on' ELSE 'off' END AS indexing_preference,
       count(*) AS owners, sum(o.live_sources) AS live_sources, sum(o.published_sources) AS published_sources
FROM (SELECT s.owner, count(*) AS live_sources, count(s.published) AS published_sources
      FROM ch_sources s WHERE NOT s.tombstone GROUP BY s.owner) o
JOIN ch_users u ON u.id = o.owner
LEFT JOIN ponygirls_indexing_preferences p ON p.service = 'chronicle' AND p.owner_key = encode(sha256(convert_to(o.owner, 'UTF8')), 'hex')
GROUP BY 2, 3 ORDER BY 2, 3;
