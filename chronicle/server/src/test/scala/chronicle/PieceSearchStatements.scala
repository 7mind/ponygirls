package chronicle

/** The statements that this build sends for the searches of a space of the form `piece`, as the last build before the
  * unit of the stored vectors sends them (`1936d9ca7`; docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md,
  * SV.R22, the negative case N7): the legs of Search and of an Archive operand through the index and exactly, the
  * counts of their visible sets, the hybrid legs, the lexical statement of the empty text, the oracle of the suites,
  * the settings of a scan and the reads of the registry of the spaces. They were taken from that build, before this
  * build's statements were made to depend on a space's form, as the statements that it prepares for the searches of
  * TextVectorSearchTest's case N7 on its fixture (three dimensions, a filter of a project, a start and a tag), each
  * with every run of white space as one space (PieceStatements.text). A part that several statements have is written
  * once: a statement is its parts put together, and it is compared whole. One statement differs from that build's, by
  * a ruling: [[space]]. And eight are not that build's but main's. Six main changed after that build and before the
  * unit landed: the six statements of an Archive operand, in the columns that a page row carries of the corpus
  * ([[archiveRanks]], [[archiveRows]]). And
  * since unit D4 those six and the two counts of an Archive operand's visible set differ from that build's in where a
  * session's tag list is built: for an expression that neither filters by `tag:` nor is ordered by Tags, as the
  * case's are, in the final select, for the page's rows, and not in `corpus` ([[archiveCorpusRest]],
  * [[archiveRanks]], [[archiveRows]]). And since unit C of the one retrieval
  * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 5 and 10.2) the eleven statements of Search's semantic
  * and hybrid searches, places 8 to 18, are the statements of the retrieval of pieces ([[PieceRetrieval]]) and no
  * build's before it: the thirteen of that build that stood there are in the unit's record with each difference.
  * And since unit AL of the campaign of the embedding models (the admitted list) three of those, the walks of the
  * vector index without a filter and a scope, places 8, 14 and 16, have the admitted sessions as a list of ids
  * ([[admittedIds]]) where they had the relation with the generations' columns ([[admitted]]), and the one with a
  * word leg, place 14, has before `reached` the relation `lineages` that `reached` joins there
  * ([[wordLegListed]]): each is its text of before once the relation is put back in the place of the list, with
  * `lineages` taken out and `reached` joining `admitted`, and nothing else of it differs.
  * And since unit D of the one retrieval (the same specification, 6 and 10.2) the case's Archive search by meaning
  * is answered by clauses: in the place of the two statements that filled its page relation stand the three of its
  * one clause's retrieval, which are the retrieval's as Search's are, over the web's admission and with the web's
  * final select.
  * And since that search stands on the line that has unit AL (unit SD, the second deployment's line: the merge of
  * unit D onto it) the first of those three, the clause's walk, has the list of ids too: the web's door gives it
  * for a clause without a field, by the agents' own builder (PostgresArchiveIndex.admitted,
  * PostgresSearch.admittedIds), where on unit D's own tree the walk had the web's relation ([[admittedOfClause]]);
  * with the relation put back it is that tree's text, and the clause's count and exact pass keep the relation.
  * And since unit NF of the campaign of the embedding models four are that unit's and no build's
  * before it: the two counts of an Archive operand's visible set and the two page statements whose operand is ranked
  * exactly, places 24, 25, 30 and 31 ([[archiveVisible]]). They ask for the search rows of the admitted sessions,
  * session by session, where those of every build before joined the corpus with the search rows; the four that
  * stood there are in the unit's record with each difference. And since unit MF of that campaign (the medium
  * filter) the count of the retrieval of pieces, places 9, 11 and 27 ([[counted]]), chooses its limit by the
  * pieces that the publications of the admitted sessions recorded and says which limit it applied: the one text
  * that stood in the three places is in the unit's record, with the difference, which is that gate alone.
  * And since unit FR of that campaign (the filter's relation, its second group; migration 045) the two statements
  * of the search under a filter, the count and the exact pass, places 11 and 12, have the relation of the admitted
  * sessions in the form that reads the marks of superseded revisions ([[admittedFiltered]]): the join takes the
  * revision's row that is not marked, the owners are asked once as the list of ids asks them, and the project is
  * asked of the first 257 characters of the row's project. Each is its text of before once those three are undone
  * in that relation, and no other of the 31 differs.
  * And since unit LC of that campaign (the list counts first) [[sent]] has 29 statements. The case's list request
  * under a restriction counts its operand's visible set first, behind the gate of the retrieval of pieces, and
  * sends no pass through the index. Of the three statements that stood last here for it, places 29 to 31, two
  * are gone: the page through the index under a restriction, which that request no longer sends, and the count up
  * to a bound under a restriction, in whose place it sends the count behind the gate. That count has no pinned
  * text, by the coordinator's ruling on the unit (no statement's text is pinned anew; NarrowFilterLegTest's cases
  * of unit LC execute the route and what it finds), and TextVectorSearchTest's case N7 compares what it recorded
  * without it. The third, the page with the operand ranked exactly under a restriction, is sent as it was and is
  * the last statement here.
  *
  * One statement here is of a space of the form `text` and no member of [[sent]]: [[archiveExactOfText]], the page
  * statement of an Archive operand ranked exactly in that form (unit NF, the coordinator's ruling 7 after the fault
  * run: no suite held its text). It stands here, beside place 25, whose pair it is: the two are the same parts but
  * for the rows that the leg ranks. TextVectorSearchTest's case after N7 compares it whole with what a list request
  * sends. */
private[chronicle] object PieceSearchStatements {
  /** GenerationRows.publishedInfo of a search row `ch` of the source `s`. */
  private val publishedInfo = "SELECT own.metadata FROM ch_revision_info own WHERE s.published=ch.generation AND own.session_id=s.id AND own.revision=ch.revision UNION ALL SELECT held.metadata FROM ch_generations p JOIN ch_revision_info held ON held.session_id=s.id AND held.revision=p.revision WHERE p.id=s.published AND s.published<>ch.generation AND (s.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=p.lineage AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1))"
  /** PostgresArchive.indexVisible: the sessions that the index shows a reader, whose owner's indexing is on. */
  private val indexVisible = "(EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=? AND ru.enabled) AND (s.owner=? OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=? AND b.user_id=s.owner)) AND NOT s.tombstone) AND (cardinality((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')]))>0 AND NOT EXISTS( SELECT 1 FROM unnest((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')])) AS indexing_owner(owner_key) LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service='chronicle' AND indexing_pref.owner_key=indexing_owner.owner_key WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,true)))"
  /** IndexProfiles.compatibleSql of the row's profile. */
  private val compatible = "EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=ch.profile AND compatible.policy IN('ContextAwareProblemsV1') AND compatible.embedding_space=? OFFSET 0)"
  /** The case's filter, a project, a start and a tag, asked of an admitted session's published generation `g` as the
    * relation of the admitted sessions asks it: the project of the first 257 characters of the revision's project,
    * the first key of the index of the revisions' rows that are not marked (PostgresSearch.filter, `keyed`). */
  private val filtered = " AND left(r.metadata->>'project',257)=? AND CASE WHEN pg_input_is_valid(r.metadata->>'startedAt','timestamptz') THEN (r.metadata->>'startedAt')::timestamptz END>=?::timestamptz AND ((r.metadata->'tags') @> ?::jsonb OR EXISTS(SELECT 1 FROM (SELECT held_t.tag FROM ch_lineage_tags held_t WHERE held_t.lineage=g.lineage AND g.lineage_version IS NOT NULL UNION ALL SELECT held_t.tag FROM ch_generation_tags held_t WHERE held_t.generation=g.id AND g.lineage_version IS NULL) tagged WHERE tagged.tag=?))"
  /** CandidateSql.rerankCtes up to the score. */
  private val ranked = ",ranked AS(SELECT *,CASE WHEN document @@ websearch_to_tsquery('english',?) THEN ts_rank_cd(document,websearch_to_tsquery('english',?)) ELSE 0 END AS lex,embedding <=> ?::vector AS distance FROM candidates),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,session_id,ordinal,id) AS lr,row_number() OVER(ORDER BY distance,session_id,ordinal,id) AS vr FROM ranked)"
  /** Its last relation: a session's best piece. */
  private val sessions = ",sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,session_id,ordinal,id)"
  /** PostgresSearch.pageStatement of a statement with a semantic leg. */
  private val page = ",result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,(SELECT count(*) FROM ann) AS ann_rows,page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id"
  /** The authorization of a row inside a leg. */
  private val authorized = s"""(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${publishedInfo}) r WHERE s.id=ch.session_id AND ${indexVisible} OFFSET 0)"""
  /** The leg's visible set from the sources' side. */
  private val visibleChunks = s"""ch_sources s JOIN ch_search_chunks ch ON ch.session_id=s.id CROSS JOIN LATERAL(${publishedInfo}) r WHERE ${indexVisible} AND ${compatible}"""
  /** GenerationRows.publishedPiece of a row: the piece is one of its session's published generation, tested by the row. */
  private def publishedPiece(row: String): String = s"""(SELECT true FROM ch_sources ks WHERE ks.id=${row}.session_id AND (ks.published=${row}.generation OR (SELECT true FROM ch_generations p WHERE p.id=ks.published AND ks.published<>${row}.generation AND (ks.published=${row}.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=p.lineage AND held_m.origin=${row}.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) AND held_m.kind='piece' AND ${row}.ordinal>=held_m.lo AND ${row}.ordinal<held_m.hi LIMIT 1)))) OFFSET 0)"""
  /** The same asked of an admitted session's lineage: the row's piece is held by the lineage of `session`. */
  private def held(session: String,row: String): String = s"""(SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=${session}.lineage AND held_m.origin=${row}.generation AND held_m.since<=${session}.lineage_version AND (held_m.until IS NULL OR held_m.until>${session}.lineage_version) AND held_m.kind='piece' AND ${row}.ordinal>=held_m.lo AND ${row}.ordinal<held_m.hi LIMIT 1)"""
  /** [[compatible]] of another row's profile. */
  private def compatibleOf(row: String): String = compatible.replace("compatible.profile=ch.profile",s"compatible.profile=${row}.profile")
  /** PieceRetrieval's relation of the sessions a search admits, up to its condition. */
  private val admittedOf = "admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM ch_sources s JOIN ch_generations g ON g.id=s.published"
  /** The relation without a filter and under the case's scope. */
  private val admitted = s"""${admittedOf} WHERE ${indexVisible})"""
  private val admittedScoped = s"""${admittedOf} WHERE ${indexVisible} AND s.id=ANY(?::uuid[]))"""
  /** PostgresArchive.indexedOwners: the owners whose sessions the index shows a reader, with [[indexVisible]]'s
    * conditions on an owner asked of the user's own row. */
  private val indexedOwners = "SELECT ou.id FROM ch_users ou WHERE ou.enabled AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=? AND ru.enabled) AND (ou.id=? OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=? AND b.user_id=ou.id)) AND (cardinality((ARRAY[encode(sha256(convert_to((ou.id),'UTF8')),'hex')]))>0 AND NOT EXISTS( SELECT 1 FROM unnest((ARRAY[encode(sha256(convert_to((ou.id),'UTF8')),'hex')])) AS indexing_owner(owner_key) LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service='chronicle' AND indexing_pref.owner_key=indexing_owner.owner_key WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,true)))"
  /** PostgresSearch.admittedIds: the relation without a filter and a scope as a list of ids, in the statements that
    * ask of it only whether a session is one of it. */
  private val admittedIds = s"""admitted AS MATERIALIZED(SELECT s.id,s.published FROM ch_sources s WHERE s.published IS NOT NULL AND s.owner=ANY(ARRAY(${indexedOwners})) AND NOT s.tombstone)"""
  /** The relation under the case's filter (PostgresSearch.admitted, `unmarked`): the revision's row of a session's
    * published generation where it is not marked superseded, and the owners asked once, as [[admittedIds]] asks
    * them. */
  private val admittedFiltered = s"""${admittedOf} JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision AND NOT r.superseded WHERE s.owner=ANY(ARRAY(${indexedOwners})) AND NOT s.tombstone${filtered})"""
  /** The admitted sessions' pieces of a compatible profile: the count's rows and the exact leg's. */
  private val admittedPieces = s"""admitted c CROSS JOIN LATERAL(SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,ch.embedding FROM ch_search_chunks ch WHERE ch.session_id=c.id AND (c.published=ch.generation OR ${held("c","ch")}) AND ${compatible} AND vector_dims(ch.embedding)=3 OFFSET 0) ch"""
  /** The vector leg's three ways (VectorWay): through the index, exactly over the admitted sessions, exactly in a scope. */
  private val walk = s"""ch_search_chunks ch WHERE vector_dims(ch.embedding)=3 AND ${compatible} AND CASE WHEN ch.session_id IN (SELECT a.id FROM admitted a) THEN ${publishedPiece("ch")} END ORDER BY l2_normalize(ch.embedding)::halfvec(3) <=> l2_normalize(?::vector)::halfvec(3) LIMIT 1000"""
  private val exact = s"""${admittedPieces} ORDER BY ch.embedding <=> ?::vector,ch.session_id,ch.ordinal,ch.id LIMIT 1000"""
  private val scoped = s"""${visibleChunks} AND vector_dims(ch.embedding)=3 AND ch.session_id=ANY(?::uuid[]) ORDER BY ch.embedding <=> ?::vector,ch.session_id,ch.ordinal,ch.id LIMIT 1000"""
  /** The relation of a vector leg, Semantic's and Hybrid's (which reads the pieces' word lists beside it). */
  private def annPlain(leg: String): String = s"""ann AS MATERIALIZED(SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,NULL::tsvector AS document,ch.embedding FROM ${leg})"""
  private def annListed(leg: String): String = s"""ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM (SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.embedding FROM ${leg}) near JOIN ch_search_words list ON list.id=near.id)"""
  /** The text's query, once. */
  private val asked = "asked AS MATERIALIZED(SELECT t.query,t.together,t.query::text=t.together::text AS plain,numnode(t.query)>0 AS worded FROM (SELECT w.query,CASE WHEN w.query::text ~ '<(-|[0-9]+)>' AND querytree(w.query)<>'T' THEN regexp_replace(querytree(w.query),'<(-|[0-9]+)>','&','g')::tsquery ELSE w.query END AS together FROM (SELECT websearch_to_tsquery('english',?) AS query) w) t)"
  /** The word leg, from the choice of its form to its candidates. `before`: what stands before `reached`; `joined`:
    * the relation of the sessions with their generations' lineage that `reached` joins. */
  private def wordLegOf(before: String,joined: String): String = s"""form AS MATERIALIZED(SELECT 2*(SELECT count(*) FROM admitted)>=(SELECT count(*) FROM ch_sources p WHERE p.published IS NOT NULL) OR querytree((SELECT a.query FROM asked a))='T' OR pg_size_bytes(current_setting('work_mem'))<pg_size_bytes(?) AS by_words),${before}reached AS MATERIALIZED(SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,c.published=ch.generation AS own,CASE WHEN c.published<>ch.generation THEN c.lineage END AS lineage,CASE WHEN c.published<>ch.generation THEN c.lineage_version END AS lineage_version FROM (SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal FROM ch_search_words ch WHERE uuid_send(ch.session_id)=ANY(ARRAY(SELECT uuid_send(x.id) FROM admitted x)) AND ch.profile=ANY(ARRAY(SELECT known.profile FROM ch_index_profiles known WHERE ${compatibleOf("known")})) AND ch.words @@ (SELECT together FROM asked) AND CASE WHEN (SELECT plain FROM asked) THEN true ELSE ch.words @@ (SELECT query FROM asked) END OFFSET 0) ch FULL JOIN ${joined} c ON c.id=ch.session_id WHERE CASE WHEN ch.id IS NULL THEN false ELSE c.id IS NOT NULL END),matched AS MATERIALIZED(SELECT m.* FROM (SELECT w.id,w.generation,w.session_id,w.revision,w.ordinal,w.words FROM ch_search_words w WHERE (SELECT a.worded FROM asked a) AND (SELECT count(*) FROM ann)>=1000 AND (SELECT g.by_words FROM form g) AND ${compatibleOf("w")} AND w.words @@ (SELECT a.query FROM asked a) AND CASE WHEN w.session_id IN (SELECT a.id FROM admitted a) THEN ${publishedPiece("w")} END UNION ALL SELECT r.id,r.generation,r.session_id,r.revision,r.ordinal,list.words FROM reached r JOIN ch_search_words list ON list.id=r.id WHERE (SELECT a.worded FROM asked a) AND (SELECT count(*) FROM ann)>=1000 AND NOT (SELECT g.by_words FROM form g) AND (r.own OR (NULL::uuid=r.generation OR ${held("r","r")}))) m LIMIT ?),worded AS MATERIALIZED(SELECT count(*)<=? AS own FROM matched),lexical AS MATERIALIZED(SELECT best.id,best.generation,best.session_id,best.revision,best.ordinal,best.words AS document,vectors.embedding FROM (SELECT m.* FROM matched m WHERE (SELECT own FROM worded) ORDER BY ts_rank_cd(m.words,(SELECT a.query FROM asked a)) DESC,m.session_id,m.ordinal,m.id LIMIT 1000) best JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=3)"""
  /** The word leg over the relation, which has the lineage of each session. */
  private val wordLeg = wordLegOf("","admitted")
  /** The word leg over the list of ids (PieceRetrieval.wordLeg, `listed`): `reached` joins `lineages`, the list's
    * sessions with their generations' lineage, which stands before it. */
  private val wordLegListed = wordLegOf("lineages AS MATERIALIZED(SELECT a.id,a.published,g.lineage,g.lineage_version FROM admitted a JOIN ch_generations g ON g.id=a.published),","lineages")
  /** The candidates of a statement without a word leg and of one with it. */
  private val candidatesPlain = "candidates AS(SELECT u.*,NULL::tsquery AS query FROM (SELECT * FROM ann) u)"
  private val candidatesWorded = "candidates AS(SELECT u.*,(SELECT a.query FROM asked a) AS query FROM (SELECT * FROM ann UNION SELECT * FROM lexical) u)"
  /** The retrieval's ranking of its candidates, whose query is a column of theirs, up to the score. */
  private val fused = ",ranked AS(SELECT *,CASE WHEN document @@ query THEN ts_rank_cd(document,query) ELSE 0 END AS lex,embedding <=> ?::vector AS distance FROM candidates),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,session_id,ordinal,id) AS lr,row_number() OVER(ORDER BY distance,session_id,ordinal,id) AS vr FROM ranked)"
  /** A statement's end from the ranking on, in Semantic mode and in Hybrid. */
  private val byMeaning = s"""${fused},scored AS(SELECT *,1.0-distance AS score FROM ranked2)${sessions}${page}"""
  private val byBoth = s"""${fused},scored AS(SELECT *,(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr) AS score FROM ranked2)${sessions}${page}"""
  /** The count of an admission's pieces, up to a limit that the statement chooses by the pieces that the
    * publications of the admitted sessions recorded under the space, added session by session until their sum
    * passes the gate's number, with whether they were within the gate (PieceRetrieval.count, since unit MF: the
    * text of before it was `WITH <admission> SELECT count(*) FROM (SELECT 1 FROM <the admitted pieces> LIMIT ?)
    * visible`). */
  private def counted(admission: String): String = s"""WITH ${admission},gate AS MATERIALIZED(SELECT NOT EXISTS(SELECT 1 FROM (SELECT sum((SELECT CASE WHEN ${compatibleOf("pg")} THEN coalesce((SELECT l.pieces FROM ch_generation_lineage l WHERE l.generation=pg.id),0) ELSE 0 END FROM ch_generations pg WHERE pg.id=t.published)) OVER (ROWS UNBOUNDED PRECEDING) AS held FROM admitted t) summed WHERE summed.held>?::bigint LIMIT 1) AS few) SELECT (SELECT count(*) FROM (SELECT 1 FROM ${admittedPieces} LIMIT (SELECT CASE WHEN g.few THEN ?::bigint ELSE ?::bigint END FROM gate g)) visible),(SELECT g.few FROM gate g)"""
  /** PostgresArchiveIndex.admitted of a clause without a field: the web's relation of the sessions a clause admits. */
  private val admittedOfClause = s"""admitted AS MATERIALIZED(SELECT c.id,c.published,c.lineage,c.lineage_version FROM (SELECT s.id,s.owner,g.id AS published,g.lineage,g.lineage_version FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE ${indexVisible}) c WHERE (true))"""
  /** A clause's statement from the ranking on, in Semantic mode: the retrieval's relations and the web's final
    * select, of each session its two best pieces (PostgresArchiveIndex.best). */
  private val clauseByMeaning = s"""${fused},scored AS(SELECT *,1.0-distance AS score FROM ranked2)${sessions} SELECT n.ann_rows,p.session_id,p.id,p.ordinal,p.score::text AS score,p.lex>0 AS worded FROM (SELECT count(*) AS ann_rows FROM ann) n LEFT JOIN LATERAL(SELECT x.* FROM (SELECT s.session_id,s.id,s.ordinal,s.score,s.lex,row_number() OVER(PARTITION BY s.session_id ORDER BY s.score DESC,s.session_id,s.ordinal,s.id) AS place FROM scored s) x WHERE x.place<=2) p ON true"""
  /** The Archive's corpus from its job columns on. */
  private val archiveCorpusRest = """, j.id AS job_id,effective.state AS job_state,effective.attempts AS job_attempts,j.error AS job_error,j.failure_stage,effective.completed_windows,effective.total_windows FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision CROSS JOIN LATERAL (SELECT (cardinality((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')]))>0 AND NOT EXISTS( SELECT 1 FROM unnest((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')])) AS indexing_owner(owner_key) LEFT JOIN ponygirls_indexing_preferences AS indexing_pref ON indexing_pref.service='chronicle' AND indexing_pref.owner_key=indexing_owner.owner_key WHERE indexing_owner.owner_key IS NULL OR NOT COALESCE(indexing_pref.admin_override,indexing_pref.user_choice,true))) AS indexing_allowed OFFSET 0) policy JOIN ch_owner_targets profile ON profile.owner=s.owner LEFT JOIN ch_generations g ON g.id=s.published AND policy.indexing_allowed LEFT JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=profile.profile CROSS JOIN LATERAL (SELECT CASE WHEN held.parked THEN 'Queued' ELSE j.state END AS state, CASE WHEN held.parked THEN greatest(j.attempts-1,0) ELSE j.attempts END AS attempts, CASE WHEN held.parked THEN NULL ELSE j.lease_until END AS lease_until, CASE WHEN held.parked THEN 0 ELSE j.completed_windows END AS completed_windows, CASE WHEN held.parked THEN NULL ELSE j.total_windows END AS total_windows FROM (SELECT CASE WHEN j.state='Running' THEN NOT (policy.indexing_allowed) OR j.indexing_epoch<>(COALESCE((SELECT sum(indexing_pref.epoch) FROM ponygirls_indexing_preferences AS indexing_pref WHERE indexing_pref.service='chronicle' AND indexing_pref.owner_key=ANY((ARRAY[encode(sha256(convert_to((s.owner),'UTF8')),'hex')]))),0)::bigint) ELSE false END AS parked OFFSET 0) held) effective WHERE EXISTS(SELECT 1 FROM ch_users ou WHERE ou.id=s.owner AND ou.enabled) AND EXISTS(SELECT 1 FROM ch_users ru WHERE ru.id=? AND ru.enabled) AND (s.owner=? OR EXISTS(SELECT 1 FROM ch_members a JOIN ch_members b ON a.group_id=b.group_id WHERE a.user_id=? AND b.user_id=s.owner)) AND NOT s.tombstone)"""
  /** The Archive's corpus with the metadata lists, a hybrid operand's word relations, and its leg up to its source. */
  private val archiveWordsLeg = s""" corpus AS MATERIALIZED(SELECT s.id,s.owner,s.revision,g.id AS published,i.metadata,i.source,i.completion,i.redacted,i.last_timestamp,i.last_timestamp_order,i.message_count,g.revision AS indexed_revision,g.id AS generation,g.passage_format AS published_format,g.lineage,g.lineage_version,policy.indexing_allowed,i.words AS metadata_words${archiveCorpusRest},q0 AS MATERIALIZED(SELECT phraseto_tsquery('english',?) AS query),w0 AS MATERIALIZED(SELECT w.session_id,min(w.ordinal) AS ordinal FROM ch_search_words w JOIN corpus c ON c.id=w.session_id WHERE w.words @@ (SELECT query FROM q0) AND c.indexing_allowed AND (c.published=w.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=c.lineage AND held_m.origin=w.generation AND held_m.since<=c.lineage_version AND (held_m.until IS NULL OR held_m.until>c.lineage_version) AND held_m.kind='piece' AND w.ordinal>=held_m.lo AND w.ordinal<held_m.hi LIMIT 1)) GROUP BY w.session_id),v0 AS MATERIALIZED(SELECT c.id FROM corpus c WHERE c.indexing_allowed AND EXISTS(SELECT 1 FROM unnest(c.metadata_words) value(list) WHERE value.list @@ (SELECT query FROM q0))),a0 AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.embedding <=> ?::vector AS distance FROM """
  /** The Archive's corpus. */
  private val archiveCorpus = s""" corpus AS MATERIALIZED(SELECT s.id,s.owner,s.revision,g.id AS published,i.metadata,i.source,i.completion,i.redacted,i.last_timestamp,i.last_timestamp_order,i.message_count,g.revision AS indexed_revision,g.id AS generation,g.passage_format AS published_format,g.lineage,g.lineage_version,policy.indexing_allowed${archiveCorpusRest}"""
  /** The rows of an operand's visible set, from the sessions' side, up to the expression's restriction
    * (PostgresArchiveIndex.visibleRows): the corpus's sessions, and of each its search rows, asked for by its id,
    * that are pieces of its published generation, of a compatible profile and of three dimensions; `columns` is what
    * is read of a row.
    *
    * `c.indexing_allowed` is held by the pinned texts alone, these and [[archiveExactOfText]]; no answer shows its
    * absence: `corpus` joins a session's generation only `AND policy.indexing_allowed`, so where an owner's indexing
    * is off `c.published` and `c.lineage` are NULL and the rows' test passes no row of the session, in any state. */
  private def archiveVisible(columns: String): String = s"""corpus c CROSS JOIN LATERAL(SELECT ${columns} FROM ch_search_chunks ch WHERE ch.session_id=c.id AND (c.published=ch.generation OR ${held("c","ch")}) AND ${compatible} AND vector_dims(ch.embedding)=3 OFFSET 0) ch WHERE c.indexing_allowed AND """
  /** The count of an operand's visible set, up to the expression's restriction. */
  private val archiveCount = s"""${archiveCorpus} SELECT count(*) FROM (SELECT 1 FROM ${archiveVisible("1")}"""
  /** The Archive's corpus and an operand's leg up to its source. */
  private val archiveLeg = s"""${archiveCorpus},a0 AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.embedding <=> ?::vector AS distance FROM """
  /** The rows that an exact leg ranks, up to the expression's restriction. */
  private val archiveExactRows = archiveVisible("ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.embedding")
  /** The exact leg, up to the expression's restriction. */
  private val archiveExactLeg = s"""${archiveLeg}${archiveExactRows}"""
  /** The leg through the index, up to its tests. */
  private val archiveIndexLeg = s"""${archiveLeg}ch_search_chunks ch WHERE vector_dims(ch.embedding)=3 AND """
  /** An operand's ranks, the matched rows and the page of a browse. The columns that a page row carries of the corpus
    * are main's since its unit of terms and of a row's bounded tags (`1010e5c67`: the corpus's columns without its
    * lists and without the session's tags, then the first 32 of the tags as `tag_values`), where 1936d9ca7 carried the
    * corpus's columns with all the tags, twice; taken again at the unit's third merge with main, from
    * `ArchiveIndex.scala` at `8477286fa` (`pageColumns`, `shownTags`). Since unit D4 the first 32 of the tags are no
    * column of `matched`: for an expression that neither filters by `tag:` nor is ordered by Tags, as the case's
    * are, the final select builds them, as `tag_values`, for the page's rows, and `corpus` builds no tag list. */
  private val archiveRows = """ LIMIT 1000),r0 AS MATERIALIZED(SELECT session_id,rank() OVER(ORDER BY nearest) AS rank FROM (SELECT session_id,min(distance) AS nearest FROM a0 GROUP BY session_id) nearest_session),matched AS MATERIALIZED(SELECT c.id,c.owner,c.revision,c.published,c.metadata,c.source,c.completion,c.redacted,c.last_timestamp,c.last_timestamp_order,c.message_count,c.indexed_revision,c.generation,c.published_format,c.lineage,c.lineage_version,c.indexing_allowed,c.job_id,c.job_state,c.job_attempts,c.job_error,c.failure_stage,c.completed_windows,c.total_windows,c.last_timestamp_order AS sort_key,(0::numeric+CASE WHEN EXISTS(SELECT 1 FROM w0 WHERE session_id=c.id) OR EXISTS(SELECT 1 FROM v0 WHERE id=c.id) THEN 1::numeric/(60+1) ELSE 0 END+COALESCE(1::numeric/(60+r0.rank),0)) AS relevance,CASE WHEN (EXISTS(SELECT 1 FROM w0 WHERE session_id=c.id) OR (EXISTS(SELECT 1 FROM a0 WHERE session_id=c.id))) THEN c.indexed_revision WHEN (EXISTS(SELECT 1 FROM v0 WHERE id=c.id)) THEN c.revision END AS matched_revision,CASE WHEN (EXISTS(SELECT 1 FROM w0 WHERE session_id=c.id) OR (EXISTS(SELECT 1 FROM a0 WHERE session_id=c.id))) THEN c.generation END AS matched_generation FROM corpus c LEFT JOIN r0 ON r0.session_id=c.id WHERE ((COALESCE(lower((c.metadata->>'project') COLLATE "pg_unicode_fast")=lower(? COLLATE "pg_unicode_fast"),false) AND (EXISTS(SELECT 1 FROM w0 WHERE session_id=c.id) OR EXISTS(SELECT 1 FROM v0 WHERE id=c.id) OR EXISTS(SELECT 1 FROM a0 WHERE session_id=c.id))))) SELECT counted.total,page.*,CASE WHEN page.id IS NOT NULL THEN to_json((ARRAY(SELECT tag FROM (SELECT jsonb_array_elements_text(page.metadata->'tags') AS tag UNION SELECT generated.tag FROM (SELECT held_t.tag FROM ch_lineage_tags held_t WHERE held_t.lineage=page.lineage AND page.lineage_version IS NOT NULL UNION ALL SELECT held_t.tag FROM ch_generation_tags held_t WHERE held_t.generation=page.generation AND page.lineage_version IS NULL) generated) tag_values ORDER BY lower(tag COLLATE "pg_unicode_fast"),tag))[1:32]) END AS tag_values,page.sort_key::text AS sort_value,page.relevance::text AS relevance_value,'[]'::jsonb AS witnesses,(SELECT count(*) FROM a0) AS ann_rows_0 FROM (SELECT count(*) AS total FROM matched) counted LEFT JOIN LATERAL(SELECT r.* FROM matched r WHERE (true) ORDER BY r.relevance DESC,r.sort_key DESC NULLS LAST,r.id LIMIT ?) page ON true ORDER BY page.relevance DESC,page.sort_key DESC NULLS LAST,"""
  /** The oracle's corpus up to its predicate. */
  private val oracleCorpus = " corpus AS MATERIALIZED(SELECT ch.id,ch.ordinal,ch_passage_words(ch.value) AS document,ch.embedding,s.id AS session_id,g.id AS generation,g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision CROSS JOIN LATERAL(SELECT coalesce(held_m.origin,held_g.id) AS origin,coalesce(held_m.lo_major,0) AS lo_major,coalesce(held_m.lo,0) AS lo,coalesce(held_m.hi_major,2147483647) AS hi_major,coalesce(held_m.hi,9223372036854775807) AS hi FROM ch_generations held_g LEFT JOIN ch_lineage_segments held_m ON held_g.lineage_version IS NOT NULL AND held_m.lineage=held_g.lineage AND held_m.kind='piece' AND held_m.since<=held_g.lineage_version AND (held_m.until IS NULL OR held_m.until>held_g.lineage_version) WHERE held_g.id=g.id AND (held_g.lineage_version IS NULL OR held_m.origin IS NOT NULL)) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi WHERE "
  /** An operand's ranks and the matched rows, up to the page's witnesses. The page row's columns are main's, as in
    * [[archiveRows]]: 1936d9ca7 had `c.*` and all the tags there. Since unit D4 the first 32 of the tags are built
    * in the final select, as there. */
  private val archiveRanks = """ LIMIT 1000),r0 AS MATERIALIZED(SELECT session_id,rank() OVER(ORDER BY nearest) AS rank FROM (SELECT session_id,min(distance) AS nearest FROM a0 GROUP BY session_id) nearest_session),matched AS MATERIALIZED(SELECT c.id,c.owner,c.revision,c.published,c.metadata,c.source,c.completion,c.redacted,c.last_timestamp,c.last_timestamp_order,c.message_count,c.indexed_revision,c.generation,c.published_format,c.lineage,c.lineage_version,c.indexing_allowed,c.job_id,c.job_state,c.job_attempts,c.job_error,c.failure_stage,c.completed_windows,c.total_windows,c.last_timestamp_order AS sort_key,(0::numeric+COALESCE(1::numeric/(60+r0.rank),0)) AS relevance,CASE WHEN false THEN c.revision WHEN (EXISTS(SELECT 1 FROM a0 WHERE session_id=c.id)) THEN c.indexed_revision END AS matched_revision,CASE WHEN NOT false AND (EXISTS(SELECT 1 FROM a0 WHERE session_id=c.id)) THEN c.generation END AS matched_generation FROM corpus c LEFT JOIN r0 ON r0.session_id=c.id WHERE ((EXISTS(SELECT 1 FROM a0 WHERE session_id=c.id)))) SELECT counted.total,page.*,CASE WHEN page.id IS NOT NULL THEN to_json((ARRAY(SELECT tag FROM (SELECT jsonb_array_elements_text(page.metadata->'tags') AS tag UNION SELECT generated.tag FROM (SELECT held_t.tag FROM ch_lineage_tags held_t WHERE held_t.lineage=page.lineage AND page.lineage_version IS NOT NULL UNION ALL SELECT held_t.tag FROM ch_generation_tags held_t WHERE held_t.generation=page.generation AND page.lineage_version IS NULL) generated) tag_values ORDER BY lower(tag COLLATE "pg_unicode_fast"),tag))[1:32]) END AS tag_values,page.sort_key::text AS sort_value,page.relevance::text AS relevance_value,"""
  /** What the index pass asks of a row, and its order. */
  private val archiveIndexTests = s""" AND CASE WHEN ch.session_id IN (SELECT c.id FROM corpus c WHERE c.indexing_allowed AND (true)) THEN (SELECT true FROM ch_sources ks WHERE ks.id=ch.session_id AND (ks.published=ch.generation OR (SELECT true FROM ch_generations p WHERE p.id=ks.published AND ks.published<>ch.generation AND (ks.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=p.lineage AND held_m.origin=ch.generation AND held_m.since<=p.lineage_version AND (held_m.until IS NULL OR held_m.until>p.lineage_version) AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1)))) OFFSET 0) END ORDER BY l2_normalize(ch.embedding)::halfvec(3) <=> l2_normalize(?::vector)::halfvec(3)${archiveRanks}"""
  /** The exact leg of an expression without a restriction, from the restriction on: its order. */
  private val archiveExactOrder = s"""(true) ORDER BY distance,ch.session_id,ch.ordinal,ch.id${archiveRanks}"""
  /** The two tables of the suites' configured space in its stored form `text` (StoredVector.Text.pieces, .vectors):
    * named by the first 32 hexadecimal digits of the space's id, the SHA-256 of the descriptor of Fixtures.config. */
  private val textPieces = "ch_text_pieces_a5cfdfe5bdc534d0f32207e2980b7059"
  private val textVectors = "ch_text_vectors_a5cfdfe5bdc534d0f32207e2980b7059"
  /** [[archiveVisible]] of the form `text`, of the columns that a leg carries of a row, up to the expression's
    * restriction (PostgresArchiveIndex.visibleRows with StoredVector.Text.keyed as its reach): the rows' test asks
    * for no dimensions, a search row of the form holding no vector; and between the rows and what is asked of the
    * session stand the two lookups by key that reach a passing row's vector, its reference by the chunk and the
    * owner's vector of the text by the owner and the text's key, each a lateral subquery of its own. */
  private val archiveVisibleOfText = s"""corpus c CROSS JOIN LATERAL(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal FROM ch_search_chunks ch WHERE ch.session_id=c.id AND (c.published=ch.generation OR ${held("c","ch")}) AND ${compatible} OFFSET 0) ch CROSS JOIN LATERAL(SELECT p.owner,p.text_key FROM ${textPieces} p WHERE p.chunk=ch.id OFFSET 0) referred CROSS JOIN LATERAL(SELECT t.embedding FROM ${textVectors} t WHERE t.owner=referred.owner AND t.text_key=referred.text_key OFFSET 0) v WHERE c.indexing_allowed AND """
  /** The page statement of a browse whose one semantic operand is ranked exactly, in a space of the form `text` and
    * of three dimensions, for an expression without a restriction: what a list request sends after its count where
    * the operand's first pass came back short. Place 25 of [[sent]] in the other form: the same corpus, ranks,
    * matched rows and page; the leg computes the distance of every row of [[archiveVisibleOfText]] behind a fence
    * (StoredVector.Text.exact) and sorts outside it. */
  val archiveExactOfText: String = s"""WITH${archiveCorpus},a0 AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.distance FROM (SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,v.embedding <=> ?::halfvec(3) AS distance FROM ${archiveVisibleOfText}(true) OFFSET 0) ch ORDER BY ch.distance,ch.session_id,ch.ordinal,ch.id${archiveRanks}'[]'::jsonb AS witnesses,(SELECT count(*) FROM a0) AS ann_rows_0 FROM (SELECT count(*) AS total FROM matched) counted LEFT JOIN LATERAL(SELECT r.* FROM matched r WHERE (true) ORDER BY r.relevance DESC,r.sort_key DESC NULLS LAST,r.id LIMIT ?) page ON true ORDER BY page.relevance DESC,page.sort_key DESC NULLS LAST,page.id"""
  /** The check of the configured space's descriptor (IndexProfiles.semantic). **The one statement of a search that
    * is not the text of `1936d9ca7`**, which sent `SELECT 1 FROM ch_embedding_spaces WHERE id=? AND
    * descriptor=?::jsonb` in its place: the same read of the same row now answers the space's stored form too, so
    * that a search sends no statement more for it (the specification's section 17, A1). */
  val space = "SELECT vector_form,id,(descriptor->>3)::int FROM ch_embedding_spaces WHERE id=? AND descriptor=?::jsonb"
  /** The statements, in the order in which the case's searches first send each. */
  val sent: List[String] = List(
    // Semantic: the index pass, the count, the exact pass.
    "SELECT t.profile,t.epoch,p.embedding_space,e.descriptor FROM ch_users u LEFT JOIN ch_owner_targets t ON t.owner=u.id LEFT JOIN ch_index_profiles p ON p.profile=t.profile LEFT JOIN ch_embedding_spaces e ON e.id=p.embedding_space WHERE u.id=? AND u.enabled",
    space,
    "SET LOCAL hnsw.iterative_scan = strict_order",
    "SET LOCAL hnsw.ef_search = 1000",
    "SET LOCAL hnsw.max_scan_tuples = 200000",
    "SET LOCAL hnsw.scan_mem_multiplier = 4",
    "SET LOCAL hnsw.max_scan_tuples = 1",
    s"""WITH ${admittedIds},${annPlain(walk)},${candidatesPlain}${byMeaning}""",
    counted(admitted),
    s"""WITH ${admitted},${annPlain(exact)},${candidatesPlain}${byMeaning}""",
    // Semantic under a filter: the count, then the exact pass, and no pass through the index.
    counted(admittedFiltered),
    s"""WITH ${admittedFiltered},${annPlain(exact)},${candidatesPlain}${byMeaning}""",
    // Semantic under a scope: its leg is the leg of the release before the unit.
    s"""WITH ${annPlain(scoped)},${candidatesPlain}${byMeaning}""",
    // Hybrid with a text. A ranking that withholds the forms through the index of a list's place sends these too.
    s"""WITH ${admittedIds},${asked},${annListed(walk)},${wordLegListed},${candidatesWorded}${byBoth}""",
    s"""WITH ${admitted},${asked},${annListed(exact)},${wordLeg},${candidatesWorded}${byBoth}""",
    // Hybrid without a text.
    s"""WITH ${admittedIds},${annListed(walk)},${candidatesPlain}${byBoth}""",
    s"""WITH ${admitted},${annListed(exact)},${candidatesPlain}${byBoth}""",
    // Hybrid under a scope.
    s"""WITH ${admittedScoped},${asked},${annListed(scoped)},${wordLeg},${candidatesWorded}${byBoth}""",
    // Lexical, the empty text.
    s"""WITH candidates AS(SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,ch.embedding,0::real AS lex FROM ch_search_chunks ch WHERE ${authorized}),scored AS(SELECT *,lex AS score FROM candidates)${sessions},result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id""",
    // The oracle, semantic.
    s"""WITH${oracleCorpus}${indexVisible} AND EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=g.profile AND compatible.policy IN('ContextAwareProblemsV1') AND compatible.embedding_space=? OFFSET 0)),ranked AS(SELECT *,ts_rank_cd(document,websearch_to_tsquery('english',?)) AS lex,embedding <=> ?::vector AS distance FROM corpus),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,session_id,ordinal,id) AS lr,row_number() OVER(ORDER BY distance,session_id,ordinal,id) AS vr FROM ranked),scored AS(SELECT *,1.0-distance AS score FROM ranked2 )${sessions},result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id""",
    // The oracle, hybrid.
    s"""WITH${oracleCorpus}${indexVisible} AND EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=g.profile AND compatible.policy IN('ContextAwareProblemsV1') AND compatible.embedding_space=? OFFSET 0)),ranked AS(SELECT *,ts_rank_cd(document,websearch_to_tsquery('english',?)) AS lex,embedding <=> ?::vector AS distance FROM corpus),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,session_id,ordinal,id) AS lr,row_number() OVER(ORDER BY distance,session_id,ordinal,id) AS vr FROM ranked),scored AS(SELECT *,(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr) AS score FROM ranked2 )${sessions},result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id""",
    // The oracle, lexical.
    s"""WITH${oracleCorpus}${indexVisible}),ranked AS(SELECT *,ts_rank_cd(document,websearch_to_tsquery('english',?)) AS lex,0.0 AS distance FROM corpus),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,session_id,ordinal,id) AS lr,row_number() OVER(ORDER BY distance,session_id,ordinal,id) AS vr FROM ranked),scored AS(SELECT *,lex AS score FROM ranked2 WHERE lex>0)${sessions},result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id""",
    // Archive browse, a semantic operand.
    s"""WITH${archiveIndexLeg}${compatible}${archiveIndexTests}'[]'::jsonb AS witnesses,(SELECT count(*) FROM a0) AS ann_rows_0 FROM (SELECT count(*) AS total FROM matched) counted LEFT JOIN LATERAL(SELECT r.* FROM matched r WHERE (true) ORDER BY r.relevance DESC,r.sort_key DESC NULLS LAST,r.id LIMIT ?) page ON true ORDER BY page.relevance DESC,page.sort_key DESC NULLS LAST,page.id""",
    s"""WITH${archiveCount}(true) LIMIT ?) visible""",
    s"""WITH${archiveExactLeg}${archiveExactOrder}'[]'::jsonb AS witnesses,(SELECT count(*) FROM a0) AS ann_rows_0 FROM (SELECT count(*) AS total FROM matched) counted LEFT JOIN LATERAL(SELECT r.* FROM matched r WHERE (true) ORDER BY r.relevance DESC,r.sort_key DESC NULLS LAST,r.id LIMIT ?) page ON true ORDER BY page.relevance DESC,page.sort_key DESC NULLS LAST,page.id""",
    // Archive search by meaning: answered by clauses, its one clause by the retrieval of pieces over the web's
    // admission, with the web's final select: the walk, the count, the exact pass. The clause has no field, so the
    // walk has the list of ids, which the web's door gives as the agents' does; the count and the exact pass have
    // the web's relation.
    s"""WITH ${admittedIds},${annPlain(walk)},${candidatesPlain}${clauseByMeaning}""",
    counted(admittedOfClause),
    s"""WITH ${admittedOfClause},${annPlain(exact)},${candidatesPlain}${clauseByMeaning}""",
    // Archive browse, a hybrid operand under a restriction. Since unit LC the request counts first and sends no pass
    // through the index: of its statements the count behind the gate has no pinned text, and the page with the
    // operand ranked exactly, which it sends as before, is the one that stands here.
    s"""WITH${archiveWordsLeg}${archiveExactRows}(COALESCE(lower((c.metadata->>'project') COLLATE "pg_unicode_fast")=lower(? COLLATE "pg_unicode_fast"),false)) ORDER BY distance,ch.session_id,ch.ordinal,ch.id${archiveRows}page.id"""
  )
}
