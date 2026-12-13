package ponygirls.clickhouse

import cats.effect.Resource
import cats.effect.IO

/** Fix only the engine's wall-clock samples. Actual units and deletes still run on the owned database. */
object ClickHouseCollectionClock:
  def over(config: EngineConfig,wire: Wire): Resource[IO,ClickHouseEngine] =
    ClickHouseEngine.over(wire,config,Pace.system)

  def engine(db: TestDatabase,config: EngineConfig,stamp: () => Long,pace: Option[ManualPace]): Resource[IO,ClickHouseEngine] =
    val real = db.wire(config.endpoint.uri)
    val clock = new Wire:
      def send(request: WireRequest): WireAnswer =
        val sample = "toUnixTimestamp64Milli(now64(3)) AS stamp"
        val query = request.query.map {
          case ("query",text) if text == Statements.headAndStamp.text || text == Statements.stamp.text =>
            ("query",text.replace(sample,s"toInt64(${stamp()}) AS stamp"))
          case entry => entry
        }
        // Queries without a payload may travel as the request's body rather than a URL parameter.
        val body = new String(request.body,java.nio.charset.StandardCharsets.UTF_8)
        val sent = if body == Statements.headAndStamp.text || body == Statements.stamp.text then
          body.replace(sample,s"toInt64(${stamp()}) AS stamp").getBytes(java.nio.charset.StandardCharsets.UTF_8)
        else request.body
        real.send(request.copy(query=query,body=sent))
    ClickHouseEngine.over(clock,config,pace.fold[Pace](Pace.system)(identity))
