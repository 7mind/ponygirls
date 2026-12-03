package blabber.storage.clickhouse

import blabber.domain.*
import java.time.Instant
import ponygirls.clickhouse.Row

/** What a message weighs in an answer of the engine: the bytes of its row's line in the answer of a range, which is
  * what the engine's answer bound (`EngineConfig.maxAnswerBytes`) is held against. A range's answer beyond that bound
  * is a read that failed, the unit's last (`store-unavailable`), and it fails the same way each time it is made; so
  * the page of a range of messages is counted from here ([[StoreShape.messagePage]]), on the heaviest row the service
  * admits, and not from the bodies alone.
  *
  * '''How an answer spells a row''' (`FORMAT JSONEachRow`: [[line]], [[text]]). The row's body is the message's JSON
  * document ([[BlabberRows.message]]) and travels as one JSON string of the line, so what the document escapes is
  * escaped a second time. A control character of a message's body is six characters of the document (`\u0001`), and
  * the server doubles the backslash: '''seven bytes for one byte of the body''', where the first form of the page
  * counted six. A quote and a backslash are two characters of the document and four bytes of the line.
  *
  * '''The heaviest row''' ([[chat]]) has every field at the heaviest value the service admits for it, and a line
  * weighs what its fields weigh together, so no row of a Chat message is heavier:
  *  - the key: the room (`Syntax.RoomId`, 63 characters) and twice ten digits, for the bucket of a store laid out
  *    with one sequence a bucket and for the sequence;
  *  - the actor, and each owner: an account id of 32 characters (`Syntax.UserId`; a username of the account module
  *    is no longer);
  *  - the sender: an id of 19 digits and a handle of an owner, a slash and a nick of 32 characters (`Syntax.Nick`);
  *    an agent session, which a message describes ([[Agent]]: the six texts at their longest, the model of slashes,
  *    the one character of them that the server escapes);
  *  - the recipients, as many as `limits.recipients`: each an id, an owner and a handle in the document, its id in
  *    `a1` and its owner in `a2`;
  *  - the body: `limits.bodyBytes` bytes, each a control character that neither the document nor the server spells
  *    short ([[BodyCharacter]]); no character weighs more for a byte of its UTF-8 form;
  *  - the sequence it replies to (ten digits), its creation time (30 characters: a time to the nanosecond, where
  *    the service's are to the millisecond) and the request id of its post (`Syntax.RequestId`: 128 printable
  *    characters, each a quote);
  *  - the outlooks: one for every other active participant of the room, `limits.participantsPerRoom - 1`, each a
  *    handle and the longest word. A post reports them for a message to the room and has no recipient then; the row
  *    counted here has both, as the port would store it.
  *
  * A System message has no recipient, no reply, no request id and no outlook; the heaviest is a topic set by an
  * agent session ([[system]]: 200 characters, `Syntax.MaxTopicChars`, each one that the server writes in six bytes),
  * which outweighs a Chat message only where `limits.bodyBytes` is below 52. [[row]] is the heavier of the two.
  *
  * '''What it relies on''': the codec of the row, the service's shapes (`Syntax`) and the server's spelling. The
  * codec is not restated here: the weight is counted on the row as [[BlabberRows.message]] encodes it, so a field
  * the codec gains is weighed without a change here. The other two are held by cases: every shape against its
  * heaviest text and every character against the two heaviest (`MessageWeightSuite`), and the count against the
  * bytes of the server's answers for such rows stored through the port (`ClickHouseStorageSuite`). */
private[clickhouse] object MessageWeight {
  /** The bytes of `value` as a JSON string of an answer, its two quotes included, as the server writes one (observed
    * on 26.10.4.207): a quote, a backslash and a slash in two bytes; a backspace, a form feed, a line feed, a
    * carriage return and a tab in two; every other character below U+0020 in six; U+2028 and U+2029 in six; every
    * other character in the bytes of its UTF-8 form. A slash is escaped unless a profile of the server says
    * otherwise (`output_format_json_escape_forward_slashes`): the longer spelling is counted. */
  def text(value: String): Long = {
    var (bytes, index) = (2L, 0)
    while (index < value.length) {
      val char = value.charAt(index)
      bytes += (char match {
        case '"' | '\\' | '/' | '\b' | '\f' | '\n' | '\r' | '\t' => 2
        case control if control < 0x20 => 6
        case '\u2028' | '\u2029' => 6
        case ascii if ascii < 0x80 => 1
        case short if short < 0x800 => 2
        // A pair of surrogates is one character of four bytes: a row's text is well-formed Unicode.
        case high if Character.isHighSurrogate(high) => index += 1; 4
        case _ => 3
      })
      index += 1
    }
    bytes
  }
  /** A 64-bit integer: its digits and two quotes. The server writes the quotes where a profile tells it to
    * (`output_format_json_quote_64bit_integers`; the engine reads both spellings): the longer one is counted. */
  private def whole(value: Long): Long = value.toString.length + 2L
  private def texts(values: Vector[String]): Long = 2L + values.iterator.map(text).sum + (values.size - 1).max(0)
  /** What a line holds beside its values. */
  private val Frame: Long = ("""{"key":,"body":,"s1":,"s2":,"n1":,"n2":,"t1":,"a1":,"a2":}""" + "\n").length.toLong
  /** The bytes of the line of `row` in the answer of a range (`ReadView.range`), its line break included; an answer
    * is its rows' lines and nothing else. */
  def line(row: Row): Long = Frame + text(row.key) + text(row.body) + text(row.columns.s1) + text(row.columns.s2) + whole(row.columns.n1) +
    whole(row.columns.n2) + whole(row.columns.t1) + texts(row.columns.a1) + texts(row.columns.a2)
  /** What the answer of a point read (`ReadView.get`) holds beside that line: the slot of the row's version, at most
    * twenty digits, and that it is not deleted. */
  val Alone: Long = (""""seq":"",""" + """"deleted":0,""").length + 20L

  // The heaviest text of each shape of the service that a message's row keeps: its longest, of the character an
  // answer writes in the most bytes. Two of the shapes admit a character that is escaped: a model a slash, a request
  // id a quote and a backslash.
  val Room: String = "r" * 63
  val Account: String = "a" * 32
  val Nick: String = "n" * 32
  val Handle: String = blabber.domain.Handle(Account, Nick).text
  val Agent: AgentInfo = AgentInfo(username = "u" * 64, hostname = "h" * 253, harness = "x" * 16, sessionId = "s" * 128, model = "/" * 200, effort = "e" * 16)
  val RequestId: String = "\"" * 128
  /** U+0001: `\u0001` in the row's document, `\\u0001` in an answer. */
  val BodyCharacter: Char = '\u0001'
  /** U+2028: a topic holds no control character, and of every other character the server writes this one, and
    * U+2029, in the most bytes (`\u2028`). */
  val TopicCharacter: Char = '\u2028'
  /** The latest time of which the store keeps a message ([[Keys.due]] counts a time's nanoseconds in a `Long`), which
    * is one to the nanosecond: no time is written in more characters, and none has more digits in `t1`. */
  val Latest: Instant = Instant.ofEpochSecond(0L, Long.MaxValue)
  private val Id = Long.MaxValue
  private val Sequence = Int.MaxValue
  /** A store laid out with one sequence a bucket has the longest keys. */
  private val Bucket = 1

  private def weighed(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Row = BlabberRows.message(StoredMessage(message, requestId, outlooks), Bucket)
  private def from(kind: MessageKind, event: Option[SystemEvent], to: Int, body: String, replyTo: Option[Int]): Message =
    Message(Room, Sequence, kind, Account, Some(Sender(Id, Handle, ParticipantKind.Agent)), Some(Agent), event, Vector.fill(to)(Recipient(Id, Account, Handle)), body, replyTo, Latest)
  /** The outlook whose word is the longest. */
  val Longest: Outlook = Outlook.values.maxBy(outlook => line(weighed(from(MessageKind.Chat, None, 0, "", None), None, Vector(RecipientOutlook(Handle, outlook)))))

  /** The row of the heaviest Chat message of a service that admits bodies of `bodyBytes` bytes, `recipients`
    * recipients of a message and `participantsPerRoom` active participants of a room. */
  def chat(bodyBytes: Int, participantsPerRoom: Int, recipients: Int): Row =
    weighed(from(MessageKind.Chat, None, recipients, BodyCharacter.toString * bodyBytes, Some(Sequence)), Some(RequestId),
      Vector.fill(participantsPerRoom - 1)(RecipientOutlook(Handle, Longest)))
  /** The row of the heaviest System message: of each event the heaviest the service records (a topic by an agent
    * session; an archive and a reopening without a sender and without a body), and of these the heaviest. */
  val system: Row = SystemEvent.values.toVector.map {
    case SystemEvent.Topic => weighed(from(MessageKind.System, Some(SystemEvent.Topic), 0, TopicCharacter.toString * Syntax.MaxTopicChars, None), None, Vector.empty)
    case event => weighed(Message(Room, Sequence, MessageKind.System, Account, None, None, Some(event), Vector.empty, "", None, Latest), None, Vector.empty)
  }.maxBy(line)
  /** The bytes of the heaviest line of a message in an answer, for a service of these three limits. */
  def row(bodyBytes: Int, participantsPerRoom: Int, recipients: Int): Long = line(chat(bodyBytes, participantsPerRoom, recipients)).max(line(system))
}
