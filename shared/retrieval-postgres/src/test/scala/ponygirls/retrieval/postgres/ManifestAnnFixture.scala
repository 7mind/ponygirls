package ponygirls.retrieval.postgres

import java.sql.Connection

/** Owns the ANN links of raw vector fixtures; ordinary fixtures use the publication writer. */
object ManifestAnnFixture {
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  val pieceColumns="namespace,part,slot,chunk_id,body,provenance,embedding,offered,segments,terms,frequencies,"+
    "lex_keys,plain_starts,plain_places,parts_starts,parts_places"
  private val BatchRows=256

  /** Address fresh or deliberately replaced vectors on this same owned connection, before commit.
    * The publication supplies its stored binding; missing rows or vectors are fixture errors, not repairs. */
  def link(c: Connection,ns: String,publication: String,part: String,first: Int,count: Int,repeated: Boolean = false): Unit = {
    require(first>=0 && count>0 && first.toLong+count<=Int.MaxValue)
    ManifestAnn.writerGate(c,ns)
    val (profile,space)=one(c,"""SELECT h.profile,h.space FROM pony_retrieval_mf_heads h
      WHERE h.namespace=? AND h.token=? AND EXISTS (SELECT 1 FROM pony_retrieval_mf_ranges r
        WHERE r.namespace=h.namespace AND r.token=h.token AND r.part=?)""",ns,publication,part)(r => (r.getString(1),r.getString(2))).get
    require(profile!=null && space!=null)
    // A caller copying one seed may link the range at once: the extra group detects a violated premise
    // without returning unbounded vector data. Arbitrary vectors still use bounded row batches.
    val batch=if(repeated) count else BatchRows
    for(start <- (first until first+count by batch)) {
      val end=start+batch.min(first+count-start)
      val vectors=rows(c,"""SELECT embedding::text,count(*) FROM pony_retrieval_mf_pieces
        WHERE namespace=? AND part=? AND slot>=? AND slot<? GROUP BY embedding::text LIMIT ?""",
        ns,part,start,end,if(repeated) 2 else batch)(r => (r.getString(1),r.getInt(2)))
      require(vectors.map(_._2).sum==end-start && vectors.forall(_._1!=null) && (!repeated || vectors.size==1),
        "raw fixture must address exactly its new vector rows")
      ManifestAnnIntern.ensureEntries(c,ns,profile,space,vectors.iterator.map((v,_) => VectorText(v)).toVector)
      val changed=if(repeated) {
        // Resolve the one key once. Every target must still match its bytes, not just its digest.
        exec(c,s"""WITH chosen AS MATERIALIZED (
            SELECT id,vector_send(embedding) AS bits FROM $Entries
            WHERE namespace=? AND profile=? AND space=? AND digest=sha256(vector_send(?::vector))
          ) UPDATE pony_retrieval_mf_pieces p SET $EntryId=e.id FROM chosen e
            WHERE p.namespace=? AND p.part=? AND p.slot>=? AND p.slot<? AND vector_send(p.embedding)=e.bits""",
          ns,profile,space,VectorText(vectors.head._1),ns,part,start,end)
      } else {
        exec(c,s"""WITH addressed AS MATERIALIZED (
            SELECT slot,vector_send(embedding) AS bits FROM pony_retrieval_mf_pieces
            WHERE namespace=? AND part=? AND slot>=? AND slot<?
          ), resolved AS MATERIALIZED (
            SELECT a.slot,e.id FROM addressed a CROSS JOIN LATERAL (
              SELECT id FROM $Entries WHERE namespace=? AND profile=? AND space=?
                AND digest=sha256(a.bits) AND vector_send(embedding)=a.bits OFFSET 0
            ) e
          ) UPDATE pony_retrieval_mf_pieces p SET $EntryId=e.id FROM resolved e
            WHERE p.namespace=? AND p.part=? AND p.slot=e.slot""",
          ns,part,start,end,ns,profile,space,ns,part)
      }
      require(changed==end-start,"raw fixture ANN binding or bytes do not match")
    }
  }
}
