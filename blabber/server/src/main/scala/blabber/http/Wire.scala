package blabber.http

import baboon.runtime.shared.{BaboonCodecContext, BaboonJsonCodec}
import blabber.api
import blabber.application.*
import blabber.auth.Actor
import blabber.domain.*
import blabber.storage.RoomSummary
import io.circe.Json
import java.time.{Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import ponygirls.losslessjson.LosslessJson
import ponygirls.retrieval.RetrievalMode

/** The wire contract 0.2.0: bounded strict JSON in, generated Baboon DTOs both ways. */
object Wire {
  val ctx: BaboonCodecContext = BaboonCodecContext.Default
  val Version = "0.2.0"
  val versions: api.VersionInfo = api.VersionInfo(Version, Version, List(Version))

  /** A request is an object of scalars, one array of strings and one object of strings. */
  private val MaxDepth = 2
  private val MaxNumberChars = 32
  private val MaxExponent = 9
  private val MalformedJson = Fault.invalid("malformed JSON")
  private val NotCanonical = Fault.invalid("request does not match the contract: every member is required (an absent optional value is null), numbers are 32-bit integers, no other member is accepted")

  /** Strict UTF-8 JSON without duplicate keys, NUL or unpaired surrogates, of at most `maxBytes`. */
  def parse(bytes: Array[Byte], maxBytes: Int): Json =
    LosslessJson.parseUtf8(bytes, LosslessJson.Limits(maxBytes, MaxDepth, MaxNumberChars, MaxExponent)).toOption
      .flatMap(value => io.circe.parser.parse(LosslessJson.encode(value)).toOption).getOrElse(throw MalformedJson)
  def encode[A](codec: BaboonJsonCodec[A], value: A): Json = codec.encode(ctx, value)
  /** The generated decoder narrows an integer beyond 32 bits, reads a number from a string, trims an enum name and
    * ignores members it does not know. A request is accepted only when it is the encoding of what it decodes to. */
  def decode[A](codec: BaboonJsonCodec[A], value: Json): A = {
    val decoded = codec.decode(ctx, value).getOrElse(throw NotCanonical)
    if (codec.encode(ctx, decoded) != value) throw NotCanonical
    decoded
  }

  /** Every timestamp on the wire: UTC with exactly three fraction digits, also when the milliseconds are zero. */
  private val TimestampFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
  def timestamp(at: Instant): String = TimestampFormat.format(at)

  def failure(fault: Fault): api.Failure = api.Failure(fault.code.wire, fault.message, fault.reason.map(_.wire))
  /** The limits the service enforces (ruling R26): the configured ones and the fixed rules of [[Syntax]]. */
  def limits(value: Limits): api.Limits = api.Limits(value.bodyBytes, value.recipients, value.postsPerMinute, value.duplicateWindow.toMillis.toInt,
    value.participantsPerRoom, Syntax.MaxAboutChars, Syntax.MaxTopicChars, value.pullMaxLimit, value.pullMaxWait.toMillis.toInt, value.historyMaxLimit)
  def identity(caller: Caller, enforced: Limits): api.Identity = api.Identity(caller.accountId, caller.accountType.wire, caller.displayName, caller.credentialId,
    caller.credential == CredentialKind.BrowserSession, Actor.of(caller.accountId), caller.administrator, versions, limits(enforced))

  private def accept(value: api.Accept): Accept = value match {
    case api.Accept.Room => Accept.Room
    case api.Accept.Own => Accept.Own
  }
  private def accept(value: Accept): api.Accept = value match {
    case Accept.Room => api.Accept.Room
    case Accept.Own => api.Accept.Own
  }
  private def activity(value: api.Activity): Activity = value match {
    case api.Activity.Unknown => Activity.Unknown
    case api.Activity.Busy => Activity.Busy
    case api.Activity.Idle => Activity.Idle
    case api.Activity.IdleNoWake => Activity.IdleNoWake
    case api.Activity.IdleBudgetSpent => Activity.IdleBudgetSpent
    case api.Activity.IdleHeld => Activity.IdleHeld
    case api.Activity.BlockedOnUser => Activity.BlockedOnUser
  }
  private def activity(value: Activity): api.Activity = value match {
    case Activity.Unknown => api.Activity.Unknown
    case Activity.Busy => api.Activity.Busy
    case Activity.Idle => api.Activity.Idle
    case Activity.IdleNoWake => api.Activity.IdleNoWake
    case Activity.IdleBudgetSpent => api.Activity.IdleBudgetSpent
    case Activity.IdleHeld => api.Activity.IdleHeld
    case Activity.BlockedOnUser => api.Activity.BlockedOnUser
  }
  private def presence(value: Presence): api.Presence = value match {
    case Presence.Online => api.Presence.Online
    case Presence.Away => api.Presence.Away
    case Presence.Left => api.Presence.Left
  }
  private def outlook(value: Outlook): api.Outlook = value match {
    case Outlook.Busy => api.Outlook.Busy
    case Outlook.Idle => api.Outlook.Idle
    case Outlook.IdleNoWake => api.Outlook.IdleNoWake
    case Outlook.BudgetSpent => api.Outlook.BudgetSpent
    case Outlook.BudgetRestored => api.Outlook.BudgetRestored
    case Outlook.Held => api.Outlook.Held
    case Outlook.BlockedOnUser => api.Outlook.BlockedOnUser
    case Outlook.Away => api.Outlook.Away
    case Outlook.NotAccepting => api.Outlook.NotAccepting
    case Outlook.Present => api.Outlook.Present
    case Outlook.Unknown => api.Outlook.Unknown
  }
  private def event(value: SystemEvent): api.SystemEvent = value match {
    case SystemEvent.Topic => api.SystemEvent.Topic
    case SystemEvent.Archived => api.SystemEvent.Archived
    case SystemEvent.Unarchived => api.SystemEvent.Unarchived
  }
  private def kind(value: ParticipantKind): api.ParticipantKind = value match {
    case ParticipantKind.Agent => api.ParticipantKind.Agent
    case ParticipantKind.Human => api.ParticipantKind.Human
  }
  private def kind(value: MessageKind): api.MessageKind = value match {
    case MessageKind.Chat => api.MessageKind.Chat
    case MessageKind.System => api.MessageKind.System
  }

  private def mode(value: api.SearchMode): RetrievalMode = value match {
    case api.SearchMode.Lexical => RetrievalMode.Lexical
    case api.SearchMode.Semantic => RetrievalMode.Semantic
    case api.SearchMode.Hybrid => RetrievalMode.Hybrid
  }
  private def mode(value: RetrievalMode): api.SearchMode = value match {
    case RetrievalMode.Lexical => api.SearchMode.Lexical
    case RetrievalMode.Semantic => api.SearchMode.Semantic
    case RetrievalMode.Hybrid => api.SearchMode.Hybrid
  }

  private def agent(value: api.AgentInfo): AgentInfo = AgentInfo(value.username, value.hostname, value.harness, value.sessionId, value.model, value.effort)
  private def agent(value: AgentInfo): api.AgentInfo = api.AgentInfo(value.username, value.hostname, value.harness, value.sessionId, value.model, value.effort)

  def attach(request: api.AttachRequest): Attach =
    Attach(request.room, request.sessionKey, agent(request.agent), request.nick, request.about, accept(request.accept), request.topic)
  def detach(request: api.DetachRequest): Detach = Detach(request.room, request.sessionKey, request.handle)
  def post(request: api.PostRequest): Post = Post(request.room, request.sessionKey, request.to.toVector, request.body, request.replyTo, request.requestId)
  def pull(request: api.PullRequest): Pull = Pull(request.room, request.sessionKey, request.after, request.limit, request.waitMs, activity(request.activity))
  def history(request: api.HistoryRequest): History = History(request.room, request.before, request.after, request.limit, request.othersDirect)
  def join(request: api.JoinRequest): Join = Join(request.room, request.about, request.topic)
  def say(request: api.SayRequest): Say = Say(request.room, request.to.toVector, request.body, request.replyTo, request.requestId)
  def markRead(request: api.MarkReadRequest): MarkRead = MarkRead(request.room, request.seq)
  def archive(request: api.ArchiveRequest): ArchiveRoom = ArchiveRoom(request.room, request.archived)
  def search(request: api.SearchRequest): Search = Search(request.query, mode(request.mode), request.room, request.direct, request.sender,
    request.includeArchived, request.othersDirect, request.offset, request.limit)

  def room(value: Room): api.RoomInfo = api.RoomInfo(value.id, value.topic, value.retentionDays, value.lastSeq, value.createdBy, timestamp(value.createdAt),
    value.archived.map(archive => timestamp(archive.at)), value.archived.map(_.by))
  /** A person's read position is never sent in a participant: only agent sessions carry their acknowledged sequence. */
  def participant(value: ParticipantView): api.Participant = {
    val p = value.participant
    val agentSession = p.kind == ParticipantKind.Agent
    api.Participant(p.handle.text, p.owner, p.nick, kind(p.kind), p.displayName, p.agent.map(agent), p.about, presence(value.presence), activity(p.activity),
      accept(p.accept), p.lastSeenAt.map(timestamp), Option.when(agentSession)(p.ackedSeq))
  }
  def message(value: Message): api.Message =
    api.Message(value.room, value.seq, kind(value.kind), value.actor, value.sender.map(_.handle), value.sender.map(s => kind(s.kind)), value.agent.map(agent),
      value.event.map(event), value.to.map(_.handle).toList, value.body, value.replyTo, timestamp(value.createdAt))
  def entry(s: RoomSummary): api.RoomEntry = {
    api.RoomEntry(room(s.room), s.member, s.reading.nonEmpty, s.people, s.agents, s.peopleOnline, s.agentsOnline, s.lastVisibleAt.map(timestamp),
      s.reading.map(_.readSeq), s.reading.map(_.unread), s.reading.map(_.unreadDirect))
  }
  def joined(value: Joined): api.JoinResult = api.JoinResult(room(value.room), participant(value.participant), value.readSeq, value.roster.map(participant).toList)
  def historyResult(value: HistoryResult): api.HistoryResult = api.HistoryResult(value.messages.map(message).toList, value.head, value.next)
  def attached(value: Attached): api.AttachResult =
    api.AttachResult(room(value.room), participant(value.participant), value.cursor, value.roster.map(participant).toList)
  def posted(value: Posted): api.PostResult =
    api.PostResult(value.seq, timestamp(value.createdAt), value.recipients.map(r => api.RecipientOutlook(r.handle, outlook(r.outlook))).toList, value.replayed)
  def pulled(value: Pulled): api.PullResult = api.PullResult(value.messages.map(message).toList, value.omitted, value.next)
  /** `countScope`: the name of the shared library's count scope, `ExactMatches` or `CandidateWindow`, as Haystack's. */
  def searchResult(value: SearchPage): api.SearchResult = api.SearchResult(
    value.hits.map(hit => api.SearchHit(message(hit.message), hit.chunkStart, hit.chunkEnd, hit.score)).toList, mode(value.mode),
    value.countScope.toString, value.total, value.rankingLimit, value.pending)
  def capabilities(value: Capabilities): api.SearchCapabilities = api.SearchCapabilities(value.modes.map(mode).toList, value.directModes.map(mode).toList)
  def roster(value: Roster): api.RosterResult = api.RosterResult(room(value.room), value.participants.map(participant).toList)
}
