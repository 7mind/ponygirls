package chronicle.storage.clickhouse

import chronicle.storage.clickhouse.ClickHouseClauseLegFixture.Part.*

/** The whole clause-search contract on the joined door, as several classes that select its cases by name prefix; the
  * last takes every case that no other selects. */
final class ClickHouseClauseLegWordsTest extends ClickHouseClauseLegSuite(Some(Words))
final class ClickHouseClauseLegFieldsTest extends ClickHouseClauseLegSuite(Some(Fields))
final class ClickHouseClauseLegTitlesTest extends ClickHouseClauseLegSuite(Some(Titles))
final class ClickHouseClauseLegWindowsTest extends ClickHouseClauseLegSuite(Some(Windows))
final class ClickHouseClauseLegPagesTest extends ClickHouseClauseLegSuite(Some(Pages))
final class ClickHouseClauseLegSpaceTest extends ClickHouseClauseLegSuite(Some(Space))
final class ClickHouseClauseLegRemainderTest extends ClickHouseClauseLegSuite(None)
