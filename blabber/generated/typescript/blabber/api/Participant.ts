import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {Accept, Accept_JsonCodec} from './Accept.js'
import {Activity, Activity_JsonCodec} from './Activity.js'
import {AgentInfo, AgentInfo_JsonCodec} from './AgentInfo.js'
import {ParticipantKind, ParticipantKind_JsonCodec} from './ParticipantKind.js'
import {Presence, Presence_JsonCodec} from './Presence.js'

export class Participant implements BaboonGeneratedLatest {
    private readonly _handle: string;
    private readonly _owner: string;
    private readonly _nick: string;
    private readonly _kind: ParticipantKind;
    private readonly _displayName: string;
    private readonly _agent: AgentInfo | undefined;
    private readonly _about: string;
    private readonly _presence: Presence;
    private readonly _activity: Activity;
    private readonly _accept: Accept;
    private readonly _lastSeenAt: string | undefined;
    private readonly _ackedSeq: number | undefined;

    constructor(handle: string, owner: string, nick: string, kind: ParticipantKind, displayName: string, agent: AgentInfo | undefined, about: string, presence: Presence, activity: Activity, accept: Accept, lastSeenAt: string | undefined, ackedSeq: number | undefined) {
        this._handle = handle
        this._owner = owner
        this._nick = nick
        this._kind = kind
        this._displayName = displayName
        this._agent = agent
        this._about = about
        this._presence = presence
        this._activity = activity
        this._accept = accept
        this._lastSeenAt = lastSeenAt
        this._ackedSeq = ackedSeq
    }

    public get handle(): string {
        return this._handle;
    }
    public get owner(): string {
        return this._owner;
    }
    public get nick(): string {
        return this._nick;
    }
    public get kind(): ParticipantKind {
        return this._kind;
    }
    public get displayName(): string {
        return this._displayName;
    }
    public get agent(): AgentInfo | undefined {
        return this._agent;
    }
    public get about(): string {
        return this._about;
    }
    public get presence(): Presence {
        return this._presence;
    }
    public get activity(): Activity {
        return this._activity;
    }
    public get accept(): Accept {
        return this._accept;
    }
    public get lastSeenAt(): string | undefined {
        return this._lastSeenAt;
    }
    public get ackedSeq(): number | undefined {
        return this._ackedSeq;
    }

    public toJSON(): Record<string, unknown> {
        return {
            handle: this._handle,
            owner: this._owner,
            nick: this._nick,
            kind: this._kind,
            displayName: this._displayName,
            agent: this._agent !== undefined ? this._agent : undefined,
            about: this._about,
            presence: this._presence,
            activity: this._activity,
            accept: this._accept,
            lastSeenAt: this._lastSeenAt !== undefined ? this._lastSeenAt : undefined,
            ackedSeq: this._ackedSeq !== undefined ? this._ackedSeq : undefined
        };
    }

    public with(overrides: {handle?: string; owner?: string; nick?: string; kind?: ParticipantKind; displayName?: string; agent?: AgentInfo | undefined; about?: string; presence?: Presence; activity?: Activity; accept?: Accept; lastSeenAt?: string | undefined; ackedSeq?: number | undefined}): Participant {
        return new Participant(
            'handle' in overrides ? overrides.handle! : this._handle,
            'owner' in overrides ? overrides.owner! : this._owner,
            'nick' in overrides ? overrides.nick! : this._nick,
            'kind' in overrides ? overrides.kind! : this._kind,
            'displayName' in overrides ? overrides.displayName! : this._displayName,
            'agent' in overrides ? overrides.agent! : this._agent,
            'about' in overrides ? overrides.about! : this._about,
            'presence' in overrides ? overrides.presence! : this._presence,
            'activity' in overrides ? overrides.activity! : this._activity,
            'accept' in overrides ? overrides.accept! : this._accept,
            'lastSeenAt' in overrides ? overrides.lastSeenAt! : this._lastSeenAt,
            'ackedSeq' in overrides ? overrides.ackedSeq! : this._ackedSeq
        );
    }

    public static fromPlain(obj: {handle: string; owner: string; nick: string; kind: ParticipantKind; displayName: string; agent: AgentInfo | undefined; about: string; presence: Presence; activity: Activity; accept: Accept; lastSeenAt: string | undefined; ackedSeq: number | undefined}): Participant {
        return new Participant(
            obj.handle,
            obj.owner,
            obj.nick,
            obj.kind,
            obj.displayName,
            obj.agent,
            obj.about,
            obj.presence,
            obj.activity,
            obj.accept,
            obj.lastSeenAt,
            obj.ackedSeq
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Participant.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Participant.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Participant'
    public baboonTypeIdentifier() {
        return Participant.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return Participant.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return Participant.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return Participant.BaboonMinReaderVersions
    }
    public static jsonCodec(): Participant_JsonCodec {
        return Participant_JsonCodec.instance
    }
}

export class Participant_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Participant): unknown {
        if (this !== Participant_JsonCodec.lazyInstance.value) {
          return Participant_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "handle": value.handle,
            "owner": value.owner,
            "nick": value.nick,
            "kind": ParticipantKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "displayName": value.displayName,
            "agent": value.agent === undefined ? null : AgentInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.agent),
            "about": value.about,
            "presence": Presence_JsonCodec.instance.encode(BaboonCodecContext.Default, value.presence),
            "activity": Activity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.activity),
            "accept": Accept_JsonCodec.instance.encode(BaboonCodecContext.Default, value.accept),
            "lastSeenAt": value.lastSeenAt === undefined ? null : value.lastSeenAt,
            "ackedSeq": value.ackedSeq === undefined ? null : value.ackedSeq,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Participant {
        if (this !== Participant_JsonCodec .lazyInstance.value) {
            return Participant_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Participant (
            obj["handle"] as string,
            obj["owner"] as string,
            obj["nick"] as string,
            ParticipantKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["displayName"] as string,
            obj["agent"] === undefined || obj["agent"] === null ? undefined : obj["agent"] === undefined || obj["agent"] === null ? undefined : AgentInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["agent"]),
            obj["about"] as string,
            Presence_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["presence"]),
            Activity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["activity"]),
            Accept_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["accept"]),
            obj["lastSeenAt"] === undefined || obj["lastSeenAt"] === null ? undefined : obj["lastSeenAt"] === undefined || obj["lastSeenAt"] === null ? undefined : obj["lastSeenAt"] as string,
            obj["ackedSeq"] === undefined || obj["ackedSeq"] === null ? undefined : obj["ackedSeq"] === undefined || obj["ackedSeq"] === null ? undefined : BaboonJsonDecode.i32(obj["ackedSeq"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Participant_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Participant_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Participant'
    public baboonTypeIdentifier() {
        return Participant_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Participant_JsonCodec())
    public static get instance(): Participant_JsonCodec {
        return Participant_JsonCodec.lazyInstance.value
    }
}