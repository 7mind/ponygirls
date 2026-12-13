package chronicle.storage.clickhouse

/** Run against the same owned pair as the functional suite. Only the fixture size differs. */
object ClickHouseTransferPublicationPayloadMeasurement {
  def main(args: Array[String]): Unit = {
    require(args.isEmpty)
    ClickHouseTransferPublicationPayloadPair.run(ClickHouseTransferPublicationPayloadPair.Cap)
  }
}
