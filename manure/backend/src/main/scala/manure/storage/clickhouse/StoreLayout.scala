package manure.storage.clickhouse

import cats.effect.IO
import ponygirls.clickhouse.{ClickHouseEngine,Row,WriteView}

/** The two rows that make a database of the engine's tables a store of Manure's: the layout's number and the number
  * the store has for itself. `migrate` writes both once, in one unit, so a store has both or neither; every unit
  * that needs a store laid out reads the layout's row at its own head.
  */
private[clickhouse] object StoreLayout:
  import ManureKinds.*
  /** What every operation of the two root ports begins with: which of the engine's tables the database holds
    * (`engine.laidOut`: one statement, which makes none). It answers whether the log, the table `control`, is there
    * for a unit to read; there are four states.
    *
    *  - Neither table: no. No row of a store exists; an observation is empty, a view is `migration-required`, a
    *    unit that may write fails by the engine, and `migrate` makes the tables.
    *  - `incarnation` alone, which a first start leaves that failed between the two tables: no, and all as with
    *    neither; `migrate` makes what is missing. That is the engine's own `incarnation`: the engine's question
    *    judges the table where it stands alone, and fails with the engine's `store-layout` where it is another's.
    *    So does every operation then, `migrate` too, which makes no `control` beside a table that the engine would
    *    refuse once it had made it.
    *  - Both: yes.
    *  - `control` without `incarnation`: refused, by every operation, `migrate` too, which would otherwise complete
    *    the tables over rows that nothing has judged. No statement of the engine leaves a database so, and the log
    *    may hold a binding and a receipt: nothing answers that the store is empty, and nothing is made.
    * @throws StoreRefusal `store-partly-there` for `control` without `incarnation`
    * @throws ponygirls.clickhouse.ClickHouseFailure `store-layout` for an `incarnation` that stands alone and is not
    *   the engine's */
  def readable(engine: ClickHouseEngine): IO[Boolean] = engine.laidOut.map { tables =>
    if tables.control && !tables.incarnation then throw StoreRefusal(StoreRefusal.Reason.PartlyThere)
    tables.control
  }

  private val random = new java.security.SecureRandom
  /** A number of 63 bits that is not 0, drawn at random, as the in-memory store draws its own: two stores laid out
    * apart from each other differ in it, and a copy of a store carries it. */
  private def draw(): Long =
    var number = 0L
    while number == 0L do number = random.nextLong() & Long.MaxValue
    number

  /** The unit of `migrate`, on the engine's tables: in a store that has no layout's row it writes that row, and
    * with it the store's number where the store has none; it writes nothing where both are there as this build
    * writes them. Of two such units at one head one commits and the other fails `conflict-with-writer`: the number
    * is drawn once for a store, when it is first laid out. A store that is laid out and has no number has lost it,
    * and is given no other: a plan made for the store names its number.
    * @throws StoreRefusal `store-layout-unknown` for a store of another layout, `store-identity-invalid` for a
    *   number that is none and for a store that is laid out and has no number; nothing was written then */
  def settle(view: WriteView): Unit = settle(view,ManureRows.layout,upgrade = false)

  private val payloadLayout = ManureRows.layout.copy(body = PayloadLayoutVersion.toString)

  // Only a writer claiming store placement may raise a v1 layout. Keep the existing store identity.
  def settlePayload(view: WriteView): Unit = settle(view,payloadLayout,upgrade = true)

  private def settle(view: WriteView,layout: Row,upgrade: Boolean): Unit =
    val found = view.getAll(List(Layout -> LayoutKey,Store -> IdentityKey),Nil).rows
    found(0).foreach { row =>
      if !(row == layout || (upgrade && ManureRows.current(row))) then throw StoreRefusal(StoreRefusal.Reason.OtherLayout)
    }
    found(1).foreach(ManureRows.identity)
    if found(0).nonEmpty && found(1).isEmpty then throw StoreRefusal(StoreRefusal.Reason.IdentityInvalid)
    if !found(0).contains(layout) then view.put(layout)
    if found(1).isEmpty then view.put(ManureRows.identity(draw()))

  /** @throws StoreRefusal `store-layout-unknown` when the layout's row is not the filesystem layout */
  def known(row: Row): Unit = if !ManureRows.current(row) then throw StoreRefusal(StoreRefusal.Reason.OtherLayout)

  /** The layout's row as a unit read it, for a unit over a store that `migrate` laid out: `unlaid` says what the
    * unit's port answers where the row is absent.
    * @throws StoreRefusal `store-layout-unknown` when the row is not this build's */
  def laidOut(row: Option[Row],unlaid: => Nothing): Unit = row.fold(unlaid)(known)

  def payloadLaidOut(row: Option[Row],unlaid: => Nothing): Unit =
    if row.getOrElse(unlaid) != payloadLayout then throw StoreRefusal(StoreRefusal.Reason.OtherLayout)
