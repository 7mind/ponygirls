-- The predicates that the statements of these experiments share, as psql variables. Each is the text of the code:
-- visible          Database.scala:272 (the reader's own sources and those of owners it shares a group with)
-- indexing_allowed ChronicleIndexing.allowsOwnerSql over IndexingPreferences.scala:72-76, with indexingPolicy.defaultEnabled true
-- index_visible    Database.scala:275
-- compatible_*     IndexProfiles.scala:79-80, :99 (a profile of an executable policy on the deployment's space)
-- known_g          the same without the space: a registered profile of an executable policy
-- psql variables used inside them: reader, space (the id of the deployment's embedding space).
\set visible 'EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=:''reader'' AND ru.enabled) AND (s.owner=:''reader'' OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=:''reader'' AND b.user_id=s.owner)) AND NOT s.tombstone'
\set indexing_allowed '(cardinality((ARRAY[encode(sha256(convert_to((s.owner),''UTF8'')),''hex'')]))>0 AND NOT EXISTS(SELECT 1 FROM unnest((ARRAY[encode(sha256(convert_to((s.owner),''UTF8'')),''hex'')])) AS indexing_owner(owner_key) LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service=''chronicle'' AND indexing_pref.owner_key=indexing_owner.owner_key WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,true)))'
\set index_visible '(' :visible ') AND ' :indexing_allowed
\set compatible_t 'EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=t.profile AND compatible.policy IN(''ContextAwareProblemsV1'') AND compatible.embedding_space=:''space'' OFFSET 0)'
\set compatible_g 'EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=g.profile AND compatible.policy IN(''ContextAwareProblemsV1'') AND compatible.embedding_space=:''space'' OFFSET 0)'
\set known_t 'EXISTS(SELECT 1 FROM ch_index_profiles known WHERE known.profile=t.profile AND known.policy IN(''ContextAwareProblemsV1'') OFFSET 0)'
\set known_g 'EXISTS(SELECT 1 FROM ch_index_profiles known WHERE known.profile=g.profile AND known.policy IN(''ContextAwareProblemsV1'') OFFSET 0)'
