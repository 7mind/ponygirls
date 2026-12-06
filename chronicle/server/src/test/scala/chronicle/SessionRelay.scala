package chronicle

import java.net.{InetAddress,ServerSocket,Socket,URI}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger}
import scala.jdk.CollectionConverters.*

/** A TCP relay in front of a case's database, which counts the sessions that a process under test opens. A process
  * whose configuration names [[url]] reaches the database through the relay, one connection of the relay for each
  * login; the suite's own fixtures go to the database directly and are not counted. The URL is production-shaped
  * (`jdbc:postgresql://host:port/database`), so the process runs its own wiring: nothing is injected into it.
  *
  * The target is the host and port of the JDBC URL of `store`'s configuration, which the fixtures' safety interlock
  * admitted before the store was made (PostgresAdapter.database), and nothing else: never the environment's URL by
  * itself, and no address that a case gives.
  *
  * That a login is one connection is held by the cases that count: they compare the connections that are open with
  * the database's own sessions from the relay's ports ([[ports]]). */
final class SessionRelay(store: PostgresStore) extends AutoCloseable {
  private val target=URI.create(store.config.jdbcUrl.stripPrefix("jdbc:"))
  private val listener=new ServerSocket(0,SessionRelay.backlog,InetAddress.getLoopbackAddress)
  /** The store's database as a process reaches it through the relay. */
  val url: String = s"jdbc:postgresql://127.0.0.1:${listener.getLocalPort}${target.getPath}"
  private val count=new AtomicInteger(0)
  /** The connections that are open, by their number: the process's socket and the relay's socket to the database. */
  private val live=new ConcurrentHashMap[Int,(Socket,Socket)]()
  private def daemon(work: => Unit): Unit = { Thread.ofPlatform().daemon().name("session-relay").start(() => try work catch { case _: java.io.IOException => () }); () }
  daemon(while(true) {
    val client=listener.accept()
    val number=count.incrementAndGet()
    // A database that cannot be reached ends the process's connection, and the relay goes on accepting.
    (try Some(new Socket(target.getHost,target.getPort)) catch { case _: java.io.IOException => client.close(); None }).foreach { database =>
      live.put(number,(client,database))
      val ended=new AtomicBoolean(false)
      // Either side's end ends the connection: both sockets are closed, once.
      def end(): Unit = if(ended.compareAndSet(false,true)) { live.remove(number); try client.close() finally database.close() }
      def forward(from: Socket,to: Socket): Unit = daemon(try { from.getInputStream.transferTo(to.getOutputStream); () } finally end())
      forward(client,database); forward(database,client)
    }
  })
  /** The connections accepted since the relay was made: the logins that the process began. */
  def accepted: Int = count.get
  /** The connections that neither side has ended. */
  def open: Int = live.size
  /** The local ports of the relay's sockets to the database for the open connections: what the database reports as
    * the client port of each of their sessions (`pg_stat_activity.client_port`). */
  def ports: List[Int] = live.values.asScala.map(_._2.getLocalPort).toList
  def close(): Unit = {
    listener.close()
    live.values.asScala.toList.foreach { (client,database) => try client.close() finally database.close() }
  }
}
object SessionRelay {
  /** Connections that may wait for the relay's accept: more than any pool of a case opens at once. */
  private val backlog = 64
}
