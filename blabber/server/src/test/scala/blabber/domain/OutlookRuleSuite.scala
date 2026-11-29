package blabber.domain

import java.time.Instant
import scala.concurrent.duration.*

/** Ruling R25 as a table over [[Outlook.of]]: every row of the rule and the precedence between rows. The recipient
  * `bob/worker` is an agent session of the account bob; `bob/human` is bob's person. */
final class OutlookRuleSuite extends munit.FunSuite {
  private val Now = Instant.parse("2026-11-27T12:00:00Z")
  private val Window = 60.seconds
  private val Within = Some(Now.minusSeconds(10))
  private val AtEdge = Some(Now.minusMillis(Window.toMillis))
  private val Stale = Some(Now.minusMillis(Window.toMillis + 1))

  private def agent(accept: Accept, seen: Option[Instant], activity: Activity): Participant =
    Participant(1, "room", "bob", "worker", ParticipantKind.Agent, "", Some(AgentInfo("", "", "pi", "w1", "", "")), Some("pi:w1"), "", ParticipantState.Active,
      accept, 0, seen, Now.minusSeconds(3600), activity, None, None)
  /** `reported`: the latest report of a live tab that still stands (R31); `seen`: the last sight. */
  private def person(reported: Option[Instant], seen: Option[Instant]): Participant =
    Participant(2, "room", "bob", "human", ParticipantKind.Human, "Bob", None, None, "", ParticipantState.Active, Accept.Room, 0, seen, Now.minusSeconds(3600),
      Activity.Unknown, None, reported)

  /** Who sends: the kind of the sender and its account. */
  private final case class From(kind: ParticipantKind, account: String)
  private val OwnPerson = From(ParticipantKind.Human, "bob")
  private val Sibling = From(ParticipantKind.Agent, "bob")
  private val OtherPerson = From(ParticipantKind.Human, "alice")
  private val OtherAgent = From(ParticipantKind.Agent, "alice")
  private val Everybody = Vector(OwnPerson, Sibling, OtherPerson, OtherAgent)

  private final case class Row(name: String, recipient: Participant, from: From, addressee: Boolean, expected: Outlook)
  private def every(name: String, recipient: Participant, from: Vector[From], expected: Outlook): Vector[Row] =
    for { sender <- from; addressee <- Vector(true, false) } yield Row(s"$name; from $sender, addressee $addressee", recipient, sender, addressee, expected)

  private val rows: Vector[Row] =
    // 1. NotAccepting: accepts its own account only and the sender's is another; it wins over Away.
    every("own only, online", agent(Accept.Own, Within, Activity.Idle), Vector(OtherPerson, OtherAgent), Outlook.NotAccepting) ++
    every("own only, stale: NotAccepting over Away", agent(Accept.Own, Stale, Activity.Busy), Vector(OtherPerson, OtherAgent), Outlook.NotAccepting) ++
    every("own only, never seen", agent(Accept.Own, None, Activity.Unknown), Vector(OtherPerson, OtherAgent), Outlook.NotAccepting) ++
    every("own only, own account", agent(Accept.Own, Within, Activity.Busy), Vector(OwnPerson, Sibling), Outlook.Busy) ++
    every("own only, own account, stale", agent(Accept.Own, Stale, Activity.Busy), Vector(OwnPerson, Sibling), Outlook.Away) ++
    // 2. Away: not seen within the window, whatever it reported; Away over a stale IdleHeld and a stale spent budget.
    Activity.values.toVector.flatMap(activity => every(s"stale $activity", agent(Accept.Room, Stale, activity), Everybody, Outlook.Away)) ++
    every("never seen", agent(Accept.Room, None, Activity.Unknown), Everybody, Outlook.Away) ++
    // 3. By the activity it last reported, seen within the window (its edge included).
    every("Busy", agent(Accept.Room, Within, Activity.Busy), Everybody, Outlook.Busy) ++
    every("Busy at the window's edge", agent(Accept.Room, AtEdge, Activity.Busy), Everybody, Outlook.Busy) ++
    every("BlockedOnUser", agent(Accept.Room, Within, Activity.BlockedOnUser), Everybody, Outlook.BlockedOnUser) ++
    every("IdleHeld: no chat message lifts a hold", agent(Accept.Room, Within, Activity.IdleHeld), Everybody, Outlook.Held) ++
    every("IdleNoWake", agent(Accept.Room, Within, Activity.IdleNoWake), Everybody, Outlook.IdleNoWake) ++
    every("Idle", agent(Accept.Room, Within, Activity.Idle), Everybody, Outlook.Idle) ++
    every("Unknown", agent(Accept.Room, Within, Activity.Unknown), Everybody, Outlook.Unknown) ++
    Vector(
      Row("spent budget, direct from the own account's person", agent(Accept.Room, Within, Activity.IdleBudgetSpent), OwnPerson, addressee = true, Outlook.BudgetRestored),
      Row("spent budget, own account only, direct from its person", agent(Accept.Own, Within, Activity.IdleBudgetSpent), OwnPerson, addressee = true, Outlook.BudgetRestored),
      Row("spent budget, a room message of the own account's person", agent(Accept.Room, Within, Activity.IdleBudgetSpent), OwnPerson, addressee = false, Outlook.BudgetSpent),
      Row("spent budget, stale, direct from the own account's person", agent(Accept.Room, Stale, Activity.IdleBudgetSpent), OwnPerson, addressee = true, Outlook.Away)) ++
    every("spent budget, a sibling session or another account", agent(Accept.Room, Within, Activity.IdleBudgetSpent), Vector(Sibling, OtherPerson, OtherAgent), Outlook.BudgetSpent) ++
    // A person: Present while a live tab's report stands (R31), within the window of its latest report; otherwise Away.
    // The last sight decides nothing: a withdrawn report is Away at once.
    every("a person whose tab reports the room", person(Within, Within), Everybody, Outlook.Present) ++
    every("a person reported at the window's edge", person(AtEdge, AtEdge), Everybody, Outlook.Present) ++
    every("a person whose report was never withdrawn and is older than the window", person(Stale, Stale), Everybody, Outlook.Away) ++
    every("a person whose last report was withdrawn, seen just now", person(None, Within), Everybody, Outlook.Away) ++
    every("a person never seen", person(None, None), Everybody, Outlook.Away)

  rows.foreach { row =>
    test(row.name) {
      assertEquals(Outlook.of(row.recipient, Now, Window, row.from.kind, row.from.account, row.addressee), row.expected)
    }
  }
}
