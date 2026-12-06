package chronicle

import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.nio.file.{Files,Path}
import java.sql.{CallableStatement,Connection,DriverManager,PreparedStatement,Statement}
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.mutable

/** The connections of a pool that keep what the pool sends to PostgreSQL as statements: for each execution of a
  * statement its text and the parameters that were bound when it executed, in the order of the executions over all
  * the pool's connections. Every statement of a connection is kept, however it was made: one that is prepared
  * (`prepareStatement`, `prepareCall`) as often as it executes, with its parameters by their places, a batch once for
  * each of its sets; one of `createStatement` with each text that it is given to execute, without parameters. The
  * pool's own statement at each borrow (Fixtures.runtimeSetupSql) is among them, so the list shows where each
  * transaction of the pool begins. What the driver sends by itself is not kept: the begin and the end of a
  * transaction, a savepoint, a session's characteristics.
  *
  * A pool over these connections is `Database.withFactory`, which has one pool: every view of that database (the
  * background and the gated admissions, the publication's and the renewals') borrows from it. So what a port built
  * on that database sends is here, and nothing else is.
  *
  * For the cases that hold code to the statements which it sent before it was changed
  * (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R16, CC.R17, CC.R21), as
  * RecordedStatements keeps the texts that a search prepares and ActivityStatements.Capture the statements of the
  * Activity reads. */
private[chronicle] final class SentStatements extends ponygirls.runtime.JdbcConnectionFactory {
  import SentStatements.{Bound,Sent}
  private val kept=new ConcurrentLinkedQueue[Sent]()
  private def forward(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
    try method.invoke(target,args*) catch { case e: InvocationTargetException => throw e.getCause }
  private def proxy[A](of: Class[A])(invoke: (Method,Array[AnyRef]) => AnyRef): A =
    Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](of),(_,method,args) => invoke(method,if(args==null) Array.empty[AnyRef] else args)).asInstanceOf[A]
  def open(url: String,properties: java.util.Properties): Connection = {
    val connection=DriverManager.getConnection(url,properties)
    proxy(classOf[Connection]) { (method,args) => (method.getName,forward(connection,method,args)) match {
      case ("prepareCall",statement: CallableStatement) => prepared(classOf[CallableStatement],statement,args(0).asInstanceOf[String])
      case ("prepareStatement",statement: PreparedStatement) => prepared(classOf[PreparedStatement],statement,args(0).asInstanceOf[String])
      case ("createStatement",statement: Statement) => direct(statement)
      case (_,answer) => answer
    }}
  }
  private val executions=Set("execute","executeQuery","executeUpdate","executeLargeUpdate")
  private val batches=Set("executeBatch","executeLargeBatch")
  /** A prepared statement of `sql`: its parameters as they are bound, by their places, and kept at each execution
    * with those bound then. A statement is kept before it is sent, so one that PostgreSQL refuses is kept too. */
  private def prepared[A<:PreparedStatement](of: Class[A],statement: A,sql: String): A = {
    val bound=mutable.SortedMap.empty[Int,Bound]; val sets=mutable.ListBuffer.empty[List[Bound]]
    proxy(of) { (method,args) =>
      (method.getName,args.toList) match {
        case (setter,(place: Integer)::value::_) if setter.startsWith("set") => bound(place.intValue)=if(setter=="setNull") Bound("null","") else Bound.of(value)
        case ("clearParameters",Nil) => bound.clear()
        case ("addBatch",Nil) => sets+=bound.values.toList
        case (name,Nil) if batches(name) => sets.foreach(set => kept.add(Sent(sql,set))); sets.clear()
        case (name,Nil) if executions(name) => kept.add(Sent(sql,bound.values.toList))
        case _ => ()
      }
      forward(statement,method,args)
    }
  }
  /** A statement that is given its texts when it executes them. */
  private def direct(statement: Statement): Statement = {
    val texts=mutable.ListBuffer.empty[String]
    proxy(classOf[Statement]) { (method,args) =>
      (method.getName,args.toList) match {
        case ("addBatch",(sql: String)::Nil) => texts+=sql
        case (name,Nil) if batches(name) => texts.foreach(sql => kept.add(Sent(sql,Nil))); texts.clear()
        case (name,(sql: String)::_) if executions(name) => kept.add(Sent(sql,Nil))
        case _ => ()
      }
      forward(statement,method,args)
    }
  }
  /** What the pool sent since the last call, in the order of the executions. */
  def taken(): List[Sent] = Iterator.continually(kept.poll()).takeWhile(_!=null).toList
}
private[chronicle] object SentStatements extends munit.Assertions {
  /** A bound parameter: the kind of the value that the code bound (not the type of the placeholder), and its text.
    * An array's text is the literal that PostgreSQL's driver sends for it. */
  final case class Bound(kind: String,value: String)
  object Bound {
    def of(value: AnyRef): Bound = value match {
      case null => Bound("null","")
      case text: String => Bound("text",text)
      case number: java.lang.Integer => Bound("int",number.toString)
      case number: java.lang.Long => Bound("long",number.toString)
      case flag: java.lang.Boolean => Bound("boolean",flag.toString)
      case id: java.util.UUID => Bound("uuid",id.toString)
      case array: java.sql.Array => Bound("array",array.toString)
      case other => Bound(other.getClass.getName,other.toString)
    }
  }
  /** One execution of a statement: its text and its parameters in the order of their places. */
  final case class Sent(sql: String,bound: List[Bound])

  private val id="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  private val hash="[0-9a-f]{64}".r
  /** What a list of sent statements is compared by with a pinned list: each statement's text as it was sent, and each
    * parameter as its kind and its text. A value that differs from one run of a fixture to the next (the id of a
    * session, a job, a run or a generation, a profile's id, a hash made from one of them) is written as the role that
    * `roles` gives it, between angle brackets. One for one: `roles` names each value by a role of its own, so two ids
    * stay two tokens and a statement that binds one in the other's place differs. A parameter that has the form of an
    * id or of a hash and no role fails the case: the fixture names every value that it makes. A role's value inside a
    * longer text (an array's literal) is replaced there too. */
  def byRole(sent: List[Sent],roles: Map[String,String]): List[(String,List[String])] = {
    assertEquals(roles.values.toList.distinct.size,roles.size,"each value has a role of its own")
    def named(text: String): String = roles.get(text) match {
      case Some(role) => s"<$role>"
      case None =>
        assert(!id.matches(text) && !hash.matches(text),s"a bound value has the form of an id or of a hash and no role: $text")
        roles.foldLeft(text) { case (replaced,(value,role)) => replaced.replace(value,s"<$role>") }
    }
    sent.map(statement => statement.sql -> statement.bound.map(parameter => s"${parameter.kind}:${named(parameter.value)}"))
  }
  /** A pinned list, as its file under server/src/test/pinned holds it: the distinct texts in the order in which they
    * were first sent (`statements`), and each execution as the place of its text among them with its parameters
    * (`sent`). Written once from a run of the code that the list pins, and by no tool since: a case reads it and
    * compares. */
  def pinned(file: Path): List[(String,List[String])] = {
    val json=Wire.parse(Files.readString(file)).hcursor
    val texts=json.get[Vector[String]]("statements").fold(error => fail(s"$file: $error"),identity)
    json.get[List[(Int,List[String])]]("sent").fold(error => fail(s"$file: $error"),identity).map((text,bound) => texts(text) -> bound)
  }
  /** `list` with the elements of each array literal among its parameters in the order of their texts, for a list
    * that binds an array whose elements the code takes in the order in which PostgreSQL returned rows to a statement
    * without an ORDER BY. That order is the heap's, which a fixture's reset by DELETE and an autovacuum move from
    * one run to the next: it is no property of the code, and a comparison that held it failed once in a dozen runs
    * of an unchanged tree. A case that pins such a list compares both the sent and the pinned list so; the pinned
    * file stays as it was written. An element is a role between angle brackets ([[byRole]]). */
  def unordered(list: List[(String,List[String])]): List[(String,List[String])] = list.map((sql,bound) => sql -> bound.map {
    case array if array.startsWith("text:{<") && array.endsWith(">}") => array.stripPrefix("text:{").stripSuffix("}").split(",(?=<)").sorted.mkString("text:{",",","}")
    case other => other
  })
  /** Fails unless `sent` is `pinned`, statement for statement in its order: at the first that differs, with both. */
  def same(sent: List[(String,List[String])],pinned: List[(String,List[String])])(using munit.Location): Unit = {
    sent.zip(pinned).zipWithIndex.find { case ((now,before),_) => now!=before }.foreach { case ((now,before),at) =>
      fail(s"statement $at of ${sent.size} differs from the pinned list (${pinned.size} statements)\nsent:   ${Json.fromString(now._1).noSpaces} ${now._2}\npinned: ${Json.fromString(before._1).noSpaces} ${before._2}")
    }
    assertEquals(sent.size,pinned.size,s"the statements beyond the shorter list: ${sent.drop(pinned.size).map(_._1.take(80))} ${pinned.drop(sent.size).map(_._1.take(80))}")
  }
}
