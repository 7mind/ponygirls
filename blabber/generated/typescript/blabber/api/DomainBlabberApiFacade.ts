

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Accept, Accept_JsonCodec, Accept_UEBACodec } from './Accept.js';
import { Ack, Ack_JsonCodec, Ack_UEBACodec } from './Ack.js';
import { Activity, Activity_JsonCodec, Activity_UEBACodec } from './Activity.js';
import { AgentInfo, AgentInfo_JsonCodec, AgentInfo_UEBACodec } from './AgentInfo.js';
import { ArchiveRequest, ArchiveRequest_JsonCodec, ArchiveRequest_UEBACodec } from './ArchiveRequest.js';
import { ArchiveResult, ArchiveResult_JsonCodec, ArchiveResult_UEBACodec } from './ArchiveResult.js';
import { AttachRequest, AttachRequest_JsonCodec, AttachRequest_UEBACodec } from './AttachRequest.js';
import { AttachResult, AttachResult_JsonCodec, AttachResult_UEBACodec } from './AttachResult.js';
import { DetachRequest, DetachRequest_JsonCodec, DetachRequest_UEBACodec } from './DetachRequest.js';
import { Failure, Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { HistoryRequest, HistoryRequest_JsonCodec, HistoryRequest_UEBACodec } from './HistoryRequest.js';
import { HistoryResult, HistoryResult_JsonCodec, HistoryResult_UEBACodec } from './HistoryResult.js';
import { Identity, Identity_JsonCodec, Identity_UEBACodec } from './Identity.js';
import { JoinRequest, JoinRequest_JsonCodec, JoinRequest_UEBACodec } from './JoinRequest.js';
import { JoinResult, JoinResult_JsonCodec, JoinResult_UEBACodec } from './JoinResult.js';
import { LeaveRequest, LeaveRequest_JsonCodec, LeaveRequest_UEBACodec } from './LeaveRequest.js';
import { Limits, Limits_JsonCodec, Limits_UEBACodec } from './Limits.js';
import { LiveFrame, LiveFrame_JsonCodec, LiveFrame_UEBACodec } from './LiveFrame.js';
import { MarkReadRequest, MarkReadRequest_JsonCodec, MarkReadRequest_UEBACodec } from './MarkReadRequest.js';
import { MarkReadResult, MarkReadResult_JsonCodec, MarkReadResult_UEBACodec } from './MarkReadResult.js';
import { Message, Message_JsonCodec, Message_UEBACodec } from './Message.js';
import { MessageKind, MessageKind_JsonCodec, MessageKind_UEBACodec } from './MessageKind.js';
import { Outlook, Outlook_JsonCodec, Outlook_UEBACodec } from './Outlook.js';
import { Participant, Participant_JsonCodec, Participant_UEBACodec } from './Participant.js';
import { ParticipantKind, ParticipantKind_JsonCodec, ParticipantKind_UEBACodec } from './ParticipantKind.js';
import { PostRequest, PostRequest_JsonCodec, PostRequest_UEBACodec } from './PostRequest.js';
import { PostResult, PostResult_JsonCodec, PostResult_UEBACodec } from './PostResult.js';
import { Presence, Presence_JsonCodec, Presence_UEBACodec } from './Presence.js';
import { PullRequest, PullRequest_JsonCodec, PullRequest_UEBACodec } from './PullRequest.js';
import { PullResult, PullResult_JsonCodec, PullResult_UEBACodec } from './PullResult.js';
import { RecipientOutlook, RecipientOutlook_JsonCodec, RecipientOutlook_UEBACodec } from './RecipientOutlook.js';
import { RoomEntry, RoomEntry_JsonCodec, RoomEntry_UEBACodec } from './RoomEntry.js';
import { RoomInfo, RoomInfo_JsonCodec, RoomInfo_UEBACodec } from './RoomInfo.js';
import { RoomsResult, RoomsResult_JsonCodec, RoomsResult_UEBACodec } from './RoomsResult.js';
import { RosterRequest, RosterRequest_JsonCodec, RosterRequest_UEBACodec } from './RosterRequest.js';
import { RosterResult, RosterResult_JsonCodec, RosterResult_UEBACodec } from './RosterResult.js';
import { SayRequest, SayRequest_JsonCodec, SayRequest_UEBACodec } from './SayRequest.js';
import { SearchCapabilities, SearchCapabilities_JsonCodec, SearchCapabilities_UEBACodec } from './SearchCapabilities.js';
import { SearchHit, SearchHit_JsonCodec, SearchHit_UEBACodec } from './SearchHit.js';
import { SearchMode, SearchMode_JsonCodec, SearchMode_UEBACodec } from './SearchMode.js';
import { SearchRequest, SearchRequest_JsonCodec, SearchRequest_UEBACodec } from './SearchRequest.js';
import { SearchResult, SearchResult_JsonCodec, SearchResult_UEBACodec } from './SearchResult.js';
import { SystemEvent, SystemEvent_JsonCodec, SystemEvent_UEBACodec } from './SystemEvent.js';
import { VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec } from './VersionInfo.js';

class DomainBlabberApiV0_2_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Accept_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Accept_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Ack_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Ack_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Activity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Activity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AgentInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AgentInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AttachRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AttachRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AttachResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AttachResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DetachRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DetachRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(HistoryRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => HistoryRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(HistoryResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => HistoryResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Identity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Identity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JoinRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JoinRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JoinResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JoinResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LeaveRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LeaveRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Limits_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Limits_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LiveFrame_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LiveFrame_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MarkReadRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MarkReadRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MarkReadResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MarkReadResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Message_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Message_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MessageKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MessageKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Outlook_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Outlook_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Participant_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Participant_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ParticipantKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ParticipantKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PostRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PostRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PostResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PostResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Presence_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Presence_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PullRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PullRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PullResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PullResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RecipientOutlook_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RecipientOutlook_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RoomEntry_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RoomEntry_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RoomInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RoomInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RoomsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RoomsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RosterRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RosterRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RosterResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RosterResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SayRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SayRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchCapabilities_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchCapabilities_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchHit_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchHit_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchMode_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchMode_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SystemEvent_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SystemEvent_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(VersionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => VersionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainBlabberApiV0_2_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Accept_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Accept_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Ack_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Ack_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Activity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Activity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AgentInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AgentInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AttachRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AttachRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AttachResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AttachResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DetachRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DetachRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Failure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(HistoryRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => HistoryRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(HistoryResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => HistoryResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Identity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Identity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JoinRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JoinRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JoinResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JoinResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LeaveRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LeaveRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Limits_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Limits_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LiveFrame_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LiveFrame_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MarkReadRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MarkReadRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MarkReadResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MarkReadResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Message_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Message_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MessageKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MessageKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Outlook_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Outlook_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Participant_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Participant_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ParticipantKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ParticipantKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PostRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PostRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PostResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PostResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Presence_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Presence_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PullRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PullRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PullResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PullResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RecipientOutlook_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RecipientOutlook_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RoomEntry_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RoomEntry_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RoomInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RoomInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RoomsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RoomsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RosterRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RosterRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RosterResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RosterResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SayRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SayRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchCapabilities_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchCapabilities_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchHit_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchHit_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchMode_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchMode_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SystemEvent_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SystemEvent_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(VersionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => VersionInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainBlabberApiV0_2_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '0.2.0'; }
}

class DomainBlabberApiV0_2_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "blabber.api/:#Accept": ['0.2.0'],
        "blabber.api/:#Ack": ['0.2.0'],
        "blabber.api/:#Activity": ['0.2.0'],
        "blabber.api/:#AgentInfo": ['0.2.0'],
        "blabber.api/:#ArchiveRequest": ['0.2.0'],
        "blabber.api/:#ArchiveResult": ['0.2.0'],
        "blabber.api/:#AttachRequest": ['0.2.0'],
        "blabber.api/:#AttachResult": ['0.2.0'],
        "blabber.api/:#DetachRequest": ['0.2.0'],
        "blabber.api/:#Failure": ['0.2.0'],
        "blabber.api/:#HistoryRequest": ['0.2.0'],
        "blabber.api/:#HistoryResult": ['0.2.0'],
        "blabber.api/:#Identity": ['0.2.0'],
        "blabber.api/:#JoinRequest": ['0.2.0'],
        "blabber.api/:#JoinResult": ['0.2.0'],
        "blabber.api/:#LeaveRequest": ['0.2.0'],
        "blabber.api/:#Limits": ['0.2.0'],
        "blabber.api/:#LiveFrame": ['0.2.0'],
        "blabber.api/:#MarkReadRequest": ['0.2.0'],
        "blabber.api/:#MarkReadResult": ['0.2.0'],
        "blabber.api/:#Message": ['0.2.0'],
        "blabber.api/:#MessageKind": ['0.2.0'],
        "blabber.api/:#Outlook": ['0.2.0'],
        "blabber.api/:#Participant": ['0.2.0'],
        "blabber.api/:#ParticipantKind": ['0.2.0'],
        "blabber.api/:#PostRequest": ['0.2.0'],
        "blabber.api/:#PostResult": ['0.2.0'],
        "blabber.api/:#Presence": ['0.2.0'],
        "blabber.api/:#PullRequest": ['0.2.0'],
        "blabber.api/:#PullResult": ['0.2.0'],
        "blabber.api/:#RecipientOutlook": ['0.2.0'],
        "blabber.api/:#RoomEntry": ['0.2.0'],
        "blabber.api/:#RoomInfo": ['0.2.0'],
        "blabber.api/:#RoomsResult": ['0.2.0'],
        "blabber.api/:#RosterRequest": ['0.2.0'],
        "blabber.api/:#RosterResult": ['0.2.0'],
        "blabber.api/:#SayRequest": ['0.2.0'],
        "blabber.api/:#SearchCapabilities": ['0.2.0'],
        "blabber.api/:#SearchHit": ['0.2.0'],
        "blabber.api/:#SearchMode": ['0.2.0'],
        "blabber.api/:#SearchRequest": ['0.2.0'],
        "blabber.api/:#SearchResult": ['0.2.0'],
        "blabber.api/:#SystemEvent": ['0.2.0'],
        "blabber.api/:#VersionInfo": ['0.2.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "blabber.api/:#Accept": { '0.2.0': 'identical' },
        "blabber.api/:#Ack": { '0.2.0': 'identical' },
        "blabber.api/:#Activity": { '0.2.0': 'identical' },
        "blabber.api/:#AgentInfo": { '0.2.0': 'identical' },
        "blabber.api/:#ArchiveRequest": { '0.2.0': 'identical' },
        "blabber.api/:#ArchiveResult": { '0.2.0': 'identical' },
        "blabber.api/:#AttachRequest": { '0.2.0': 'identical' },
        "blabber.api/:#AttachResult": { '0.2.0': 'identical' },
        "blabber.api/:#DetachRequest": { '0.2.0': 'identical' },
        "blabber.api/:#Failure": { '0.2.0': 'identical' },
        "blabber.api/:#HistoryRequest": { '0.2.0': 'identical' },
        "blabber.api/:#HistoryResult": { '0.2.0': 'identical' },
        "blabber.api/:#Identity": { '0.2.0': 'identical' },
        "blabber.api/:#JoinRequest": { '0.2.0': 'identical' },
        "blabber.api/:#JoinResult": { '0.2.0': 'identical' },
        "blabber.api/:#LeaveRequest": { '0.2.0': 'identical' },
        "blabber.api/:#Limits": { '0.2.0': 'identical' },
        "blabber.api/:#LiveFrame": { '0.2.0': 'identical' },
        "blabber.api/:#MarkReadRequest": { '0.2.0': 'identical' },
        "blabber.api/:#MarkReadResult": { '0.2.0': 'identical' },
        "blabber.api/:#Message": { '0.2.0': 'identical' },
        "blabber.api/:#MessageKind": { '0.2.0': 'identical' },
        "blabber.api/:#Outlook": { '0.2.0': 'identical' },
        "blabber.api/:#Participant": { '0.2.0': 'identical' },
        "blabber.api/:#ParticipantKind": { '0.2.0': 'identical' },
        "blabber.api/:#PostRequest": { '0.2.0': 'identical' },
        "blabber.api/:#PostResult": { '0.2.0': 'identical' },
        "blabber.api/:#Presence": { '0.2.0': 'identical' },
        "blabber.api/:#PullRequest": { '0.2.0': 'identical' },
        "blabber.api/:#PullResult": { '0.2.0': 'identical' },
        "blabber.api/:#RecipientOutlook": { '0.2.0': 'identical' },
        "blabber.api/:#RoomEntry": { '0.2.0': 'identical' },
        "blabber.api/:#RoomInfo": { '0.2.0': 'identical' },
        "blabber.api/:#RoomsResult": { '0.2.0': 'identical' },
        "blabber.api/:#RosterRequest": { '0.2.0': 'identical' },
        "blabber.api/:#RosterResult": { '0.2.0': 'identical' },
        "blabber.api/:#SayRequest": { '0.2.0': 'identical' },
        "blabber.api/:#SearchCapabilities": { '0.2.0': 'identical' },
        "blabber.api/:#SearchHit": { '0.2.0': 'identical' },
        "blabber.api/:#SearchMode": { '0.2.0': 'identical' },
        "blabber.api/:#SearchRequest": { '0.2.0': 'identical' },
        "blabber.api/:#SearchResult": { '0.2.0': 'identical' },
        "blabber.api/:#SystemEvent": { '0.2.0': 'identical' },
        "blabber.api/:#VersionInfo": { '0.2.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainBlabberApiV0_2_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainBlabberApiV0_2_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainBlabberApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('blabber.api', '0.2.0'),
            () => new DomainBlabberApiV0_2_0JsonCodecs(),
            () => new DomainBlabberApiV0_2_0UebaCodecs(),
            () => new DomainBlabberApiV0_2_0Conversions(),
            () => new DomainBlabberApiV0_2_0Meta(),
        );
    }
}