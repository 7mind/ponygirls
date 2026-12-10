package manure

/** Internal scheduling capabilities, not requirements of the portable payload port. */
private[manure] object PayloadExecution:
  /** Requires a store guard that excludes competing writers between metadata units. The service holds its gate
    * across byte verification/repair and the metadata writer that revalidates the snapshot. */
  trait VerifyBetweenUnits:
    self: Payloads =>

  /** A positive bound on one streaming read. The HTTP route still supplies the exact remaining range. */
  trait ReadBlock:
    self: OpenedPayload =>
    def readBlockBytes: Int

  /** A committed cleanup checkpoint, not a completed sweep. The next pass needs newly read metadata IDs. */
  final class CleanupIncomplete extends java.io.IOException("payload cleanup incomplete; more remains")
