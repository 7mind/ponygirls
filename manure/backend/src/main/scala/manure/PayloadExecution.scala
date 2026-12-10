package manure

/** Internal scheduling capabilities, not requirements of the portable payload port. */
private[manure] object PayloadExecution:
  /** The service holds its gate across verification and the following metadata writer; a store guard excludes
    * any other process that could change the verified payload namespace in that interval. */
  trait VerifyBetweenUnits:
    self: Payloads =>

  /** A bound on one streaming read. The HTTP route still supplies the exact remaining range. */
  trait ReadBlock:
    self: OpenedPayload =>
    def readBlockBytes: Int

  /** A committed cleanup checkpoint, not a completed sweep. The next pass needs newly read metadata IDs. */
  final class CleanupIncomplete extends java.io.IOException("payload version scan bound exceeded; more remains")
