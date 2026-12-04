package manure.storage.clickhouse

import ponygirls.clickhouse.{Row,WriteView}

/** The two rows that make a database of the engine's tables a store of Manure's: the layout's number and the number
  * the store has for itself. `migrate` writes both once, in one unit, so a store has both or neither; every unit
  * that needs a store laid out reads the layout's row at its own head.
  */
private[clickhouse] object StoreLayout:
  import ManureKinds.*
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
  def settle(view: WriteView): Unit =
    val found = view.getAll(List(Layout -> LayoutKey,Store -> IdentityKey),Nil).rows
    found(0).foreach(known)
    found(1).foreach(ManureRows.identity)
    if found(0).nonEmpty && found(1).isEmpty then throw StoreRefusal(StoreRefusal.Reason.IdentityInvalid)
    if found(0).isEmpty then view.put(ManureRows.layout)
    if found(1).isEmpty then view.put(ManureRows.identity(draw()))

  /** @throws StoreRefusal `store-layout-unknown` when the layout's row is not this build's */
  def known(row: Row): Unit = if !ManureRows.current(row) then throw StoreRefusal(StoreRefusal.Reason.OtherLayout)

  /** The layout's row as a unit read it, for a unit over a store that `migrate` laid out: `unlaid` says what the
    * unit's port answers where the row is absent.
    * @throws StoreRefusal `store-layout-unknown` when the row is not this build's */
  def laidOut(row: Option[Row],unlaid: => Nothing): Unit = row.fold(unlaid)(known)
