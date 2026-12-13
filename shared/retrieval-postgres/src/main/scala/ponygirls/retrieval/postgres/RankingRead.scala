package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,ResultSet,SQLException}
import java.util.UUID
import org.postgresql.util.{PSQLException,PSQLState}
import scala.concurrent.duration.*
import scala.util.Using
import scala.util.control.NonFatal

/** Owns inputs and a bounded stream of refs on the caller's connection. The DECLARE pins the only data snapshot;
  * staging and timeout management neither observe index data nor require writes to a table (even on read-only units). */
private[postgres] object RankingRead {
  import Jdbc.*
  private val BindBytes=1024*1024
  private val ParamOverhead=16L // includes the length word and, for array estimates, an element's framing
  val InputBatchBytes=BindBytes/2
  private val Input="pony_retrieval.t3_input_"
  private val Timeout="statement_timeout"
  private val ResultBufferProperty="maxResultBuffer"
  private val PhysicalBytes=0x3fffffffL // PostgreSQL large-message/varlena allocation limit
  private val BindEnvelopeBytes=256L // length, names, counts and result format codes; per-parameter overhead is separate
  private val ScopeMarker="/*t3_scope*/"
  def indivisible(sql: String): String = sql.replace("?","?"+ScopeMarker)
  def indivisible(plan: RetrievalPlan): RetrievalPlan = plan.copy(sql=indivisible(plan.sql))
  private def capacity(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)

  /** A cheap lower bound before allocating the bytea parameters; BindPlan measures the actual encoded bytes. */
  def checkScopeOperands(program: AttributeFilter.Program): Unit = {
    import AttributeFilter.*
    val lower=program.steps.iterator.collect {
      case Step.Atom(Equal(_,value)) => value.value.length.toLong
      case Step.Atom(Range(_,from,to)) => (from.iterator++to.iterator).map(_.value.length.toLong).sum
    }.sum
    if(lower>=PhysicalBytes) capacity()
  }
  private def fixed(value: Value): Boolean = value match {
    case _: Int | _: Long | _: Boolean | _: BigDecimal | _: java.time.Instant => true
    case _ => false
  }
  private def cost(value: Value): Long = ParamOverhead+(value match {
    case x: String => 4L*x.length
    case x: Array[Byte] => 2L*x.length
    case VectorText(x) => x.length.toLong
    case BytesArray(xs) => xs.iterator.map(x => ParamOverhead+2L*x.length).sum
    case Ints(xs) => ParamOverhead*xs.size
    case Longs(xs) => (ParamOverhead+8L)*xs.size
    case _ => 64L
  })

  private final case class Parameter(value: Value,after: String,scope: Boolean) {
    def indivisible: Boolean = scope || fixed(value)
    def wireBytes: Long = ParamOverhead+(value match {
      case s: String => s.getBytes(UTF_8).length.toLong
      case b: Array[Byte] => b.length.toLong
      case _ => cost(value) // includes array header/element framing for the scope's int4 register arrays
    })
  }
  private final class BindPlan(plan: RetrievalPlan) {
    private val fragments=plan.sql.split("\\?",-1)
    require(fragments.length==plan.args.size+1,"T3 SQL must use placeholders only for bound values")
    val prefix=fragments.head
    val params=plan.args.iterator.zip(fragments.iterator.drop(1)).map { (value,after) =>
      Parameter(value,after.stripPrefix(ScopeMarker),after.startsWith(ScopeMarker))
    }.toVector
    // The complete scope travels in the DECLARE's Bind. Refuse an unrepresentable scope before even sending
    // timeout management or divisible inputs. Use only remaining message space for direct divisible binds.
    private val scopeBytes=params.iterator.filter(_.indivisible).map(_.wireBytes).sum
    if(scopeBytes+BindEnvelopeBytes>=PhysicalBytes) capacity()
    val remainingBytes=BindBytes.toLong.min(PhysicalBytes-BindEnvelopeBytes-scopeBytes-1L)
  }

  private final class InputBatches(stage: (String,String,Value) => Unit) {
    private var slots=0
    def size: Int = slots
    private def put(cast: String,arg: Value): Int = {
      val slot=slots
      slots+=1
      stage(Input+slot,cast,arg)
      slot
    }
    private def setting(slot: String): String = s"current_setting('$Input'||($slot)::text)"
    private def raw(bytes: Array[Byte]): String = {
      if(bytes.length>=PhysicalBytes) capacity()
      if(bytes.isEmpty) "''::bytea"
      else {
        val first=slots
        bytes.grouped(InputBatchBytes).foreach(part => put("encode(?::bytea,'base64')",part))
        s"""(SELECT string_agg(decode(${setting("idx")},'base64'),''::bytea ORDER BY idx)
          FROM generate_series($first,${slots-1}) AS staged(idx))"""
      }
    }
    private def array[A](items: Vector[A],kind: String,weight: A => Long,pack: Vector[A] => Value,wide: A => String): String = {
      val parts=Vector.newBuilder[String]
      var base=0
      var end=0
      var size=0L
      def ordinary(): Unit = if(base<end) {
        val slot=put(s"(?::$kind[])::text",pack(items.slice(base,end)))
        parts+=s"SELECT $base+pos AS n,value FROM unnest(${setting(slot.toString)}::$kind[]) WITH ORDINALITY AS item(value,pos)"
        base=end; size=0L
      }
      while(end<items.size) {
        val item=items(end)
        val cost=weight(item)
        if(size+cost>InputBatchBytes) ordinary()
        if(cost>InputBatchBytes) {
          parts+=s"SELECT ${end.toLong+1} AS n,${wide(item)} AS value"
          end+=1; base=end
        } else {
          size+=cost; end+=1
        }
      }
      ordinary()
      val rows=parts.result()
      if(rows.isEmpty) s"ARRAY[]::$kind[]"
      else s"ARRAY(SELECT value FROM (${rows.mkString(" UNION ALL ")}) inputs ORDER BY n)"
    }
    private def staged(value: Value): String = value match {
      case s: String => s"convert_from(${raw(s.getBytes(UTF_8))},'UTF8')"
      case bytes: Array[Byte] => raw(bytes)
      case BytesArray(xs) => array[Array[Byte]](xs,"bytea",x => ParamOverhead+2L*x.length,BytesArray.apply,raw)
      case Ints(xs) => array[Int](xs,"int4",_ => ParamOverhead,Ints.apply,_.toString)
      case Longs(xs) => array[Long](xs,"int8",_ => ParamOverhead+8L,Longs.apply,n => s"($n)::bigint")
      case VectorText(s) => s"convert_from(${raw(s.getBytes(UTF_8))},'UTF8')"
      case _: Int | _: Long | _: Boolean | _: BigDecimal | _: java.time.Instant =>
        throw new IllegalStateException("fixed-size retrieval argument cannot exceed a bind batch")
    }
    def bind(plan: BindPlan): RetrievalPlan = {
      val sql=new StringBuilder(plan.prefix)
      val bound=List.newBuilder[Value]
      var remaining=plan.remainingBytes
      plan.params.foreach { parameter =>
        val value=parameter.value
        val n=cost(value)
        if(parameter.indivisible) { sql.append('?'); bound+=value }
        else if(n<=remaining) { sql.append('?'); bound+=value; remaining-=n }
        else sql.append(staged(value))
        sql.append(parameter.after)
      }
      RetrievalPlan(sql.result(),bound.result())
    }
  }

  private def exceededResultBuffer(error: SQLException): Boolean = error match {
    case pg: PSQLException if pg.getServerErrorMessage==null && pg.getSQLState==PSQLState.COMMUNICATION_ERROR.getState =>
      Option(pg.getMessage).exists(_.contains(ResultBufferProperty))
    case _ => false
  }

  def checkInputs(plan: RetrievalPlan): Unit = { new BindPlan(plan); () }

  enum StreamFailure {
    case Selection(error: SQLException,elapsedNanos: Long,armedMillis: Long)
    case Cleanup(error: Throwable)
  }
  final case class Observe(initialTimeoutMillis: Long,report: StreamFailure => Unit)

  def stream(c: Connection,plan: RetrievalPlan,order: String,time: ReadDeadline.Running)(row: ResultSet => Unit): Unit =
    stream(c,plan,order,time,None)(row)

  def stream(c: Connection,plan: RetrievalPlan,order: String,time: ReadDeadline.Running,observer: Option[Observe])(row: ResultSet => Unit): Unit = {
    val binds=time.run(new BindPlan(plan))
    val cursor="pony_rank_"+UUID.randomUUID().toString.replace("-","")
    var failedSql=false
    var declared=false
    def sql[A](run: => A): A = try run catch {
      case e: SQLException =>
        failedSql=true
        // The statement hit a physical result/datum limit or an explicitly configured read-work limit.
        if(e.getSQLState=="54000" || e.getSQLState=="54001" || e.getSQLState=="53400" || exceededResultBuffer(e)) capacity()
        throw e
    }
    // pgjdbc's isValid(0) is an empty simple-protocol query: it resets maxResultBuffer's counter, which the
    // driver's extended FETCH executions share. It does not read rows, end the transaction or change the portal.
    def resetResultBuffer(): Unit = time.run {
      sql {
        if(!c.isValid(0)) throw new SQLException("retrieval cursor connection unavailable",PSQLState.CONNECTION_FAILURE.getState)
      }
    }
    val original=if(time.remainingNanos.isEmpty) None else Some(time.run {
      resetResultBuffer()
      sql(one(c,s"SELECT (extract(epoch FROM current_setting('$Timeout')::interval)*1000)::bigint")(_.getLong(1))).get
    })
    var timeoutChanged=false
    var armedMillis=observer.fold(0L)(_.initialTimeoutMillis)
    def selection[A](send: => A): A = observer match {
      case None => send
      case Some(observe) =>
        val started=System.nanoTime()
        try send catch {
          case e: SQLException =>
            observe.report(StreamFailure.Selection(e,System.nanoTime()-started,armedMillis))
            throw e
        }
    }
    def command[A](run: => A): A = time.run {
      original.foreach { limit =>
        val left=time.remainingNanos.get
        time.check()
        val millis=((left-1)/1.millis.toNanos+1).min(Int.MaxValue.toLong)
        val target=if(limit==0L) millis else limit.min(millis)
        sql(exec(c,s"SET LOCAL $Timeout = $target"))
        armedMillis=target
        timeoutChanged=true
      }
      time.run(run)
    }
    // set_config returns the input; don't echo the staged data through the JDBC answer buffer.
    val inputs=new InputBatches((name,expression,arg) => command(sql(exec(c,s"SELECT 1 WHERE set_config(?,$expression,true) IS NULL",name,arg))))
    var error: Throwable=null
    try {
      val staged=inputs.bind(binds)
      val ordered=if(order.isEmpty) staged.sql else s"${staged.sql} ORDER BY $order"
      command {
        val declare=s"DECLARE $cursor NO SCROLL CURSOR FOR $ordered"
        sql {
          if(observer.isEmpty) exec(c,declare,staged.args*)
          else Using.resource(c.prepareStatement(declare)) { p =>
            bind(p,staged.args)
            selection(p.executeUpdate())
          }
        }
        declared=true
      }
      var more=true
      while(more) {
        command(resetResultBuffer())
        more=command {
          // JDBC exposes no maxResultBuffer getter on the caller's connection. With opaque version/id widths,
          // only one indivisible row can be fetched safely at a time for every configured byte envelope.
          Using.resource(c.prepareStatement(s"FETCH FORWARD 1 FROM $cursor")) { p =>
            Using.resource(sql(selection(p.executeQuery()))) { r =>
              time.check()
              val found=sql(r.next())
              if(found) time.run(row(r))
              found
            }
          }
        }
      }
    } catch { case NonFatal(e) => error=e; throw e }
    finally if(!failedSql) {
      try {
        if(declared) exec(c,s"CLOSE $cursor")
        if(inputs.size>0) exec(c,s"SELECT 1 FROM generate_series(0,?) AS staged(idx) WHERE set_config('$Input'||idx::text,'',true) IS NULL",inputs.size-1)
        if(timeoutChanged) exec(c,s"SET LOCAL $Timeout = ${original.get}")
      } catch {
        case NonFatal(e) =>
          observer.foreach(_.report(StreamFailure.Cleanup(e)))
          if(error!=null) error.addSuppressed(e) else throw e
      }
    }
    time.check()
  }
}
