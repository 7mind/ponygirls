

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Accept, Accept_JsonCodec } from './Accept.js';
import { Ack, Ack_JsonCodec } from './Ack.js';
import { Activity, Activity_JsonCodec } from './Activity.js';
import { AgentInfo, AgentInfo_JsonCodec } from './AgentInfo.js';
import { ArchiveRequest, ArchiveRequest_JsonCodec } from './ArchiveRequest.js';
import { ArchiveResult, ArchiveResult_JsonCodec } from './ArchiveResult.js';
import { AttachRequest, AttachRequest_JsonCodec } from './AttachRequest.js';
import { AttachResult, AttachResult_JsonCodec } from './AttachResult.js';
import { DetachRequest, DetachRequest_JsonCodec } from './DetachRequest.js';
import { Failure, Failure_JsonCodec } from './Failure.js';
import { HistoryRequest, HistoryRequest_JsonCodec } from './HistoryRequest.js';
import { HistoryResult, HistoryResult_JsonCodec } from './HistoryResult.js';
import { Identity, Identity_JsonCodec } from './Identity.js';
import { JoinRequest, JoinRequest_JsonCodec } from './JoinRequest.js';
import { JoinResult, JoinResult_JsonCodec } from './JoinResult.js';
import { LeaveRequest, LeaveRequest_JsonCodec } from './LeaveRequest.js';
import { Limits, Limits_JsonCodec } from './Limits.js';
import { LiveFrame, LiveFrame_JsonCodec } from './LiveFrame.js';
import { MarkReadRequest, MarkReadRequest_JsonCodec } from './MarkReadRequest.js';
import { MarkReadResult, MarkReadResult_JsonCodec } from './MarkReadResult.js';
import { Message, Message_JsonCodec } from './Message.js';
import { MessageKind, MessageKind_JsonCodec } from './MessageKind.js';
import { Outlook, Outlook_JsonCodec } from './Outlook.js';
import { Participant, Participant_JsonCodec } from './Participant.js';
import { ParticipantKind, ParticipantKind_JsonCodec } from './ParticipantKind.js';
import { PostRequest, PostRequest_JsonCodec } from './PostRequest.js';
import { PostResult, PostResult_JsonCodec } from './PostResult.js';
import { Presence, Presence_JsonCodec } from './Presence.js';
import { PullRequest, PullRequest_JsonCodec } from './PullRequest.js';
import { PullResult, PullResult_JsonCodec } from './PullResult.js';
import { RecipientOutlook, RecipientOutlook_JsonCodec } from './RecipientOutlook.js';
import { RoomEntry, RoomEntry_JsonCodec } from './RoomEntry.js';
import { RoomInfo, RoomInfo_JsonCodec } from './RoomInfo.js';
import { RoomsResult, RoomsResult_JsonCodec } from './RoomsResult.js';
import { RosterRequest, RosterRequest_JsonCodec } from './RosterRequest.js';
import { RosterResult, RosterResult_JsonCodec } from './RosterResult.js';
import { SayRequest, SayRequest_JsonCodec } from './SayRequest.js';
import { SearchCapabilities, SearchCapabilities_JsonCodec } from './SearchCapabilities.js';
import { SearchHit, SearchHit_JsonCodec } from './SearchHit.js';
import { SearchMode, SearchMode_JsonCodec } from './SearchMode.js';
import { SearchRequest, SearchRequest_JsonCodec } from './SearchRequest.js';
import { SearchResult, SearchResult_JsonCodec } from './SearchResult.js';
import { SystemEvent, SystemEvent_JsonCodec } from './SystemEvent.js';
import { VersionInfo, VersionInfo_JsonCodec } from './VersionInfo.js';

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