package ponygirls.clickhouse

import cats.effect.{IO, Resource}

object HeldReadEngine {
  def over(wire: Wire, configured: EngineConfig): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, configured, Pace.system)
}
