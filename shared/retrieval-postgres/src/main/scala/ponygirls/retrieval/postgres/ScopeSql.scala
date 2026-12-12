package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import java.sql.Connection

private[postgres] object ScopeSql {
  import Jdbc.*

  def account(value: String): Array[Byte] = { SourceAdmission.checkKey(value); bytes(value) }
  def principals(labels: Principals): String = {
    Principals.check(labels)
    labels.values.iterator.map(key).toList.sorted.mkString(",")
  }
  val audience = "EXISTS(SELECT 1 FROM pony_retrieval_audience acl WHERE acl.namespace=s.namespace AND acl.source_id=s.id AND acl.principal=ANY(string_to_array(?,',')))"

  private[postgres] def filter(leaf: AttributeFilter.Leaf,manifest: Boolean): RetrievalPlan = {
    val fields=if(manifest) "pony_retrieval_mf_pairs f WHERE f.namespace=s.namespace AND f.root=s.root"
      else "pony_retrieval_attributes f WHERE f.namespace=s.namespace AND f.source_id=s.id"
    def exists(key: AttributeKey,predicate: String,args: List[Value]): RetrievalPlan =
      RetrievalPlan(s"EXISTS(SELECT 1 FROM $fields AND f.key=?$predicate)",key.value::args)
    leaf match {
      case AttributeFilter.Equal(key,value) => exists(key," AND f.value=?",List(bytes(value.value)))
      case AttributeFilter.Range(key,from,to) =>
        val lower=from.map(v => " AND f.value>=?" -> bytes(v.value))
        val upper=to.map(v => " AND f.value<=?" -> bytes(v.value))
        val bounds=lower.toList++upper.toList
        exists(key,bounds.map(_._1).mkString,bounds.map(_._2))
    }
  }
  private def filters(input: Vector[AttributeFilter],batched: Boolean,manifest: Boolean): RetrievalPlan = {
    import AttributeFilter.Step.*
    val program=AttributeFilter.compile(input)
    if(batched) RankingRead.checkScopeOperands(program)
    if(program.steps.forall(_.isInstanceOf[Atom]) && program.roots.forall(_>0)) {
      val tests=program.steps.collect { case Atom(leaf) => filter(leaf,manifest) }
      RetrievalPlan(tests.map(t => " AND "+t.sql).mkString,tests.toList.flatMap(_.args))
    } else {
      val atoms=Vector.newBuilder[RetrievalPlan]
      var number=0
      val code=program.steps.map {
        case Atom(leaf) => number+=1; atoms+=filter(leaf,manifest); (number,0,0)
        case Both(left,right) => (left,right,1)
        case Either(left,right) => (left,right,0)
      }
      val tests=atoms.result()
      val array=tests.map(_.sql).mkString("ARRAY[",",","]")
      RetrievalPlan(s" AND pony_retrieval_scope_holds($array,?::int[],?::int[],?::int[],?::int[])",
        tests.toList.flatMap(_.args)++List(Ints(code.map(_._1)),Ints(code.map(_._2)),Ints(code.map(_._3)),Ints(program.roots)))
    }
  }

  // Drive the join from the enabled reader, through the reader's groups to enabled owners, then to sources.
  // Digests are lookup accelerators: every join also requires equality of the complete raw bytes.
  private val readerSources = """(WITH reader AS MATERIALIZED (
        SELECT a.namespace,a.account FROM pony_retrieval_enabled_accounts a CROSS JOIN (VALUES (?::text,?::bytea)) r(ns,account)
        WHERE a.namespace=r.ns AND sha256(a.account)=sha256(r.account) AND a.account=r.account), owners AS (
        SELECT namespace,account FROM reader UNION
        SELECT o.namespace,o.account FROM reader r
        JOIN pony_retrieval_memberships m ON m.namespace=r.namespace AND sha256(m.account)=sha256(r.account) AND m.account=r.account
        JOIN pony_retrieval_memberships peer ON peer.namespace=m.namespace AND sha256(peer.group_key)=sha256(m.group_key) AND peer.group_key=m.group_key
        JOIN pony_retrieval_enabled_accounts o ON o.namespace=peer.namespace AND sha256(o.account)=sha256(peer.account) AND o.account=peer.account)
      SELECT owned.* FROM owners o CROSS JOIN LATERAL (
        SELECT s.* FROM pony_retrieval_source_admission binding JOIN pony_retrieval_sources s
          ON s.namespace=binding.namespace AND s.id=binding.source_id
        WHERE binding.namespace=o.namespace AND sha256(binding.account)=sha256(o.account) AND binding.account=o.account OFFSET 0) owned) s"""

  private val targetedReader = """ AND EXISTS(
    SELECT 1 FROM pony_retrieval_source_admission binding
    JOIN pony_retrieval_enabled_accounts o ON o.namespace=binding.namespace AND sha256(o.account)=sha256(binding.account) AND o.account=binding.account
    JOIN pony_retrieval_enabled_accounts r ON r.namespace=binding.namespace
    CROSS JOIN (VALUES (?::bytea)) input(account)
    WHERE binding.namespace=s.namespace AND binding.source_id=s.id AND sha256(r.account)=sha256(input.account) AND r.account=input.account
      AND (binding.account=r.account OR EXISTS(
        SELECT 1 FROM pony_retrieval_memberships m JOIN pony_retrieval_memberships peer
          ON peer.namespace=m.namespace AND sha256(peer.account)=sha256(binding.account) AND peer.account=binding.account
          AND sha256(peer.group_key)=sha256(m.group_key) AND peer.group_key=m.group_key
        WHERE m.namespace=r.namespace AND sha256(m.account)=sha256(r.account) AND m.account=r.account)))"""

  def sources(ns: String,scope: RetrievalScope,byId: Boolean): RetrievalPlan = sources(ns,scope,byId,manifest=false)
  def sources(ns: String,scope: RetrievalScope,byId: Boolean,manifest: Boolean): RetrievalPlan =
    sources(ns,scope,byId,batched=false,manifest)
  def rankedSources(ns: String,scope: RetrievalScope,manifest: Boolean): RetrievalPlan = sources(ns,scope,byId=false,batched=true,manifest)

  def rankedSources(ns: String,request: RankRequest,manifest: Boolean): RetrievalPlan = request.restriction match {
    case None => rankedSources(ns,request.scope,manifest)
    case Some(ids) =>
      val source=sources(ns,request.scope,byId=true,batched=true,manifest)
      // Use byte-sized batches here. At 24,506 UUIDs the small label/among batches would
      // stage hundreds of settings per scan, leaving little direct bind space for retained slots.
      val keys=keyRelation(ids.values,Int.MaxValue)
      source.copy(sql=source.sql+s" AND s.id IN (${keys.sql})",args=source.args++keys.args)
  }

  private val KeysPerBatch=64
  private val KeyBytesPerBatch=1024*1024
  private def keyRelation(values: Set[String],keysPerBatch: Int): RetrievalPlan = {
    val batches=Vector.newBuilder[String]
    val batch=new StringBuilder
    var keys=0
    def flush(): Unit = if(keys!=0) { batches+=batch.result(); batch.clear(); keys=0 }
    values.iterator.map(key).foreach { encoded =>
      if(keys==keysPerBatch || batch.length.toLong+1+encoded.length>KeyBytesPerBatch) flush()
      if(keys!=0) batch.append(',')
      batch.append(encoded); keys+=1
    }
    flush()
    val args=batches.result()
    if(args.isEmpty) RetrievalPlan("SELECT NULL::text WHERE false",Nil)
    else RetrievalPlan(s"SELECT id FROM (VALUES ${args.map(_ => "(?::text)").mkString(",")}) batches(encoded)"+
      " CROSS JOIN LATERAL unnest(string_to_array(encoded,',')) wanted(id)",args.toList)
  }
  private def sources(ns: String,scope: RetrievalScope,byId: Boolean,batched: Boolean,manifest: Boolean): RetrievalPlan = {
    EpochSeconds.check(scope.now)
    val base=if(manifest) "pony_retrieval_mf_read_sources s" else "pony_retrieval_sources s"
    def scoped(text: String): String = if(manifest) text.replace("pony_retrieval_sources","pony_retrieval_mf_read_sources")
      .replace("pony_retrieval_source_admission","pony_retrieval_mf_read_source_admission") else text
    val audienceTest=if(manifest) "s.audience && string_to_array(?,',')" else audience
    val (from,fromArgs,admission,admissionArgs)=scope.admission match {
      case labels: Principals if batched =>
        Principals.check(labels)
        val keys=keyRelation(labels.values,KeysPerBatch)
        val test=if(manifest) s" AND EXISTS(SELECT 1 FROM (${keys.sql}) labels(id) WHERE labels.id=ANY(s.audience))"
          else s" AND EXISTS(SELECT 1 FROM pony_retrieval_audience acl WHERE acl.namespace=s.namespace AND acl.source_id=s.id AND acl.principal IN (${keys.sql}))"
        (base,Nil,test,keys.args)
      case labels: Principals => (base,List.empty[Value]," AND "+audienceTest,List[Value](principals(labels)))
      case SourceAdmission.Reader(reader) if byId || scope.among.nonEmpty => (base,Nil,scoped(targetedReader),List[Value](account(reader)))
      case SourceAdmission.Reader(reader) => (scoped(readerSources),List[Value](ns,account(reader)),"",Nil)
    }
    val compiled=filters(scope.filters,batched,manifest)
    val among=scope.among.map { ids =>
      val relation=if(batched) keyRelation(ids.values,KeysPerBatch) else RetrievalPlan("SELECT id FROM unnest(string_to_array(?,',')) AS wanted_ids(id)",
        List(ids.values.iterator.map(key).toList.sorted.mkString(",")))
      relation.copy(sql=s" AND s.id IN (${relation.sql})")
    }
    val predicate=RetrievalPlan(s"SELECT s.* FROM $from WHERE s.namespace=? AND s.head_generation<>'' AND s.eligible AND (? OR NOT s.archived) AND (s.expires_at IS NULL OR s.expires_at>?)"+
      admission+compiled.sql,fromArgs++List[Value](ns,scope.includeArchived,scope.now.value)++admissionArgs++compiled.args)
    val source=if(batched) RankingRead.indivisible(predicate) else predicate
    RetrievalPlan(source.sql+among.fold("")(_.sql),source.args++among.toList.flatMap(_.args))
  }

  def setEnabled(c: Connection,ns: String,name: String,enabled: Boolean): Unit = {
    val raw=account(name)
    if(enabled) exec(c,"INSERT INTO pony_retrieval_enabled_accounts VALUES(?,?) ON CONFLICT DO NOTHING",ns,raw)
    else exec(c,"DELETE FROM pony_retrieval_enabled_accounts WHERE namespace=? AND sha256(account)=sha256(?::bytea) AND account=?",ns,raw,raw)
    ()
  }
  def setMembership(c: Connection,ns: String,name: String,group: String,member: Boolean): Unit = {
    val raw=account(name); val groupKey=account(group)
    if(member) exec(c,"INSERT INTO pony_retrieval_memberships VALUES(?,?,?) ON CONFLICT DO NOTHING",ns,raw,groupKey)
    else exec(c,"DELETE FROM pony_retrieval_memberships WHERE namespace=? AND sha256(account)=sha256(?::bytea) AND account=? AND group_key=?",ns,raw,raw,groupKey)
    ()
  }
}
