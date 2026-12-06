-- U7c reading c6 (counts and forms only: no id, no model name and no address is read or returned): the registered
-- profiles by the form of their descriptors. A descriptor written under model identity v1 began with the label
-- "index-profile-descriptor-v1" and held, as the first member of its second element, the SHA-256 of the annotation
-- endpoint's address (IndexProfiles.scala:33, :36 and :43 at d1983098b; :22 and :26 at 3a13e3468^). The retirement of
-- v1 kept the registry rows of retired policies with their descriptors unchanged
-- (docs/drafts/20261118-1100-legacy-data-retirement.md, 2.2, step 4).
-- Answers the outline's point 7: whether one of the two values that a v1 profile id was computed from is still in
-- the registry, in how many rows and under how many distinct values. It does not return the value.
SELECT now() AT TIME ZONE 'utc' AS read_at_utc, p.policy,
       coalesce(p.descriptor->>0 = 'index-profile-descriptor-v1', false) AS v1_label,
       CASE WHEN jsonb_typeof(p.descriptor) = 'array' THEN jsonb_array_length(p.descriptor) END AS members,
       CASE WHEN jsonb_typeof(p.descriptor->1) = 'array' THEN jsonb_array_length(p.descriptor->1) END AS annotation_members,
       coalesce(p.descriptor->1->>0 ~ '^[0-9a-f]{64}$', false) AS first_annotation_member_is_a_hash,
       count(*) AS profiles,
       count(DISTINCT p.descriptor->1->>0) FILTER (WHERE p.descriptor->1->>0 ~ '^[0-9a-f]{64}$') AS distinct_hashes,
       count(t.profile) AS targeted,
       (SELECT count(*) FROM ch_embedding_spaces e WHERE e.descriptor->>0 IS DISTINCT FROM 'embedding-space-v2') AS spaces_not_of_v2
FROM ch_index_profiles p
LEFT JOIN (SELECT DISTINCT profile FROM ch_owner_targets) t ON t.profile = p.profile
GROUP BY 2, 3, 4, 5, 6 ORDER BY 2, 3, 4, 5, 6;
