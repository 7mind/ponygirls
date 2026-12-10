package ponygirls.retrieval.clickhouse

private[clickhouse] object ManifestRows {
  val Life = "retrieval.stage-life"
  val Version = "retrieval.stage-version"
  val Stage = "retrieval.stage-attempt"
  val Range = "retrieval.stage-range"
  val PieceId = "retrieval.stage-piece-id"
  val Head = "retrieval.stage-head"
  val Description = "retrieval.stage-description"
  val PairPage = "retrieval.stage-pair-page"
  val Queue = "retrieval.stage-queue"
  val Checkpoint = "retrieval.stage-checkpoint"
  val Kinds: Vector[String] = Vector(Life, Version, Stage, Range, PieceId, Head, Description, PairPage, Queue, Checkpoint)
}
