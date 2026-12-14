package chronicle.storage.clickhouse

import chronicle.{ArchiveClauseSearchContract, ManifestArchiveRules}

/** What the clause-search contract needs of the joined door, composed from the merged shared-door fixture
  * ([[ClickHouseSharedDoorAdapter]]: the ordinary joined storage, a restart that really redeploys, the product's account
  * update) and nothing of its own: no hook, no helper and no expectation is overridden. The flat score is the one
  * the product's rules state, not a PostgreSQL decimal. */
private[clickhouse] object ClickHouseClauseLegFixture {
  val flat: String = ManifestArchiveRules.flatScore.toPlainString

  /** The cases that put a candidate window's crowd of real publications beside the case's own sessions, grouped by the
    * case-name prefixes of their rows in the contract; the remainder takes every case that none selects. */
  enum Part(val prefixes: List[String]) {
    case Words extends Part(List("F1 (", "F2 (OR.R13, OR.R14)"))
    case Fields extends Part(List("F4 (", "F6 ("))
    case Titles extends Part(List("H1 (", "H2 ("))
    case Windows extends Part(List("H5 (", "H6 ("))
    case Pages extends Part(List("F7 ("))
    case Space extends Part(List("F8 ("))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}

private[clickhouse] abstract class ClickHouseClauseLegSuite(part: Option[ClickHouseClauseLegFixture.Part])
    extends ArchiveClauseSearchContract(ClickHouseSharedDoorAdapter, ClickHouseClauseLegFixture.flat) with ClickHouseSharedDoorLoads {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseClauseLegFixture.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name.take(60)).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered
}
