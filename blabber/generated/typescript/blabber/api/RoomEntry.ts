import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {RoomInfo, RoomInfo_JsonCodec} from './RoomInfo.js'

export class RoomEntry implements BaboonGeneratedLatest {
    private readonly _room: RoomInfo;
    private readonly _member: boolean;
    private readonly _joined: boolean;
    private readonly _people: number;
    private readonly _agents: number;
    private readonly _peopleOnline: number;
    private readonly _agentsOnline: number;
    private readonly _lastVisibleAt: string | undefined;
    private readonly _readSeq: number | undefined;
    private readonly _unread: number | undefined;
    private readonly _unreadDirect: number | undefined;

    constructor(room: RoomInfo, member: boolean, joined: boolean, people: number, agents: number, peopleOnline: number, agentsOnline: number, lastVisibleAt: string | undefined, readSeq: number | undefined, unread: number | undefined, unreadDirect: number | undefined) {
        this._room = room
        this._member = member
        this._joined = joined
        this._people = people
        this._agents = agents
        this._peopleOnline = peopleOnline
        this._agentsOnline = agentsOnline
        this._lastVisibleAt = lastVisibleAt
        this._readSeq = readSeq
        this._unread = unread
        this._unreadDirect = unreadDirect
    }

    public get room(): RoomInfo {
        return this._room;
    }
    public get member(): boolean {
        return this._member;
    }
    public get joined(): boolean {
        return this._joined;
    }
    public get people(): number {
        return this._people;
    }
    public get agents(): number {
        return this._agents;
    }
    public get peopleOnline(): number {
        return this._peopleOnline;
    }
    public get agentsOnline(): number {
        return this._agentsOnline;
    }
    public get lastVisibleAt(): string | undefined {
        return this._lastVisibleAt;
    }
    public get readSeq(): number | undefined {
        return this._readSeq;
    }
    public get unread(): number | undefined {
        return this._unread;
    }
    public get unreadDirect(): number | undefined {
        return this._unreadDirect;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            member: this._member,
            joined: this._joined,
            people: this._people,
            agents: this._agents,
            peopleOnline: this._peopleOnline,
            agentsOnline: this._agentsOnline,
            lastVisibleAt: this._lastVisibleAt !== undefined ? this._lastVisibleAt : undefined,
            readSeq: this._readSeq !== undefined ? this._readSeq : undefined,
            unread: this._unread !== undefined ? this._unread : undefined,
            unreadDirect: this._unreadDirect !== undefined ? this._unreadDirect : undefined
        };
    }

    public with(overrides: {room?: RoomInfo; member?: boolean; joined?: boolean; people?: number; agents?: number; peopleOnline?: number; agentsOnline?: number; lastVisibleAt?: string | undefined; readSeq?: number | undefined; unread?: number | undefined; unreadDirect?: number | undefined}): RoomEntry {
        return new RoomEntry(
            'room' in overrides ? overrides.room! : this._room,
            'member' in overrides ? overrides.member! : this._member,
            'joined' in overrides ? overrides.joined! : this._joined,
            'people' in overrides ? overrides.people! : this._people,
            'agents' in overrides ? overrides.agents! : this._agents,
            'peopleOnline' in overrides ? overrides.peopleOnline! : this._peopleOnline,
            'agentsOnline' in overrides ? overrides.agentsOnline! : this._agentsOnline,
            'lastVisibleAt' in overrides ? overrides.lastVisibleAt! : this._lastVisibleAt,
            'readSeq' in overrides ? overrides.readSeq! : this._readSeq,
            'unread' in overrides ? overrides.unread! : this._unread,
            'unreadDirect' in overrides ? overrides.unreadDirect! : this._unreadDirect
        );
    }

    public static fromPlain(obj: {room: RoomInfo; member: boolean; joined: boolean; people: number; agents: number; peopleOnline: number; agentsOnline: number; lastVisibleAt: string | undefined; readSeq: number | undefined; unread: number | undefined; unreadDirect: number | undefined}): RoomEntry {
        return new RoomEntry(
            obj.room,
            obj.member,
            obj.joined,
            obj.people,
            obj.agents,
            obj.peopleOnline,
            obj.agentsOnline,
            obj.lastVisibleAt,
            obj.readSeq,
            obj.unread,
            obj.unreadDirect
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomEntry.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomEntry.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomEntry'
    public baboonTypeIdentifier() {
        return RoomEntry.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RoomEntry.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RoomEntry.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RoomEntry.BaboonMinReaderVersions
    }
    public static jsonCodec(): RoomEntry_JsonCodec {
        return RoomEntry_JsonCodec.instance
    }
}

export class RoomEntry_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RoomEntry): unknown {
        if (this !== RoomEntry_JsonCodec.lazyInstance.value) {
          return RoomEntry_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": RoomInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.room),
            "member": value.member,
            "joined": value.joined,
            "people": value.people,
            "agents": value.agents,
            "peopleOnline": value.peopleOnline,
            "agentsOnline": value.agentsOnline,
            "lastVisibleAt": value.lastVisibleAt === undefined ? null : value.lastVisibleAt,
            "readSeq": value.readSeq === undefined ? null : value.readSeq,
            "unread": value.unread === undefined ? null : value.unread,
            "unreadDirect": value.unreadDirect === undefined ? null : value.unreadDirect,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RoomEntry {
        if (this !== RoomEntry_JsonCodec .lazyInstance.value) {
            return RoomEntry_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RoomEntry (
            RoomInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["room"]),
            obj["member"] as boolean,
            obj["joined"] as boolean,
            BaboonJsonDecode.i32(obj["people"]),
            BaboonJsonDecode.i32(obj["agents"]),
            BaboonJsonDecode.i32(obj["peopleOnline"]),
            BaboonJsonDecode.i32(obj["agentsOnline"]),
            obj["lastVisibleAt"] === undefined || obj["lastVisibleAt"] === null ? undefined : obj["lastVisibleAt"] === undefined || obj["lastVisibleAt"] === null ? undefined : obj["lastVisibleAt"] as string,
            obj["readSeq"] === undefined || obj["readSeq"] === null ? undefined : obj["readSeq"] === undefined || obj["readSeq"] === null ? undefined : BaboonJsonDecode.i32(obj["readSeq"]),
            obj["unread"] === undefined || obj["unread"] === null ? undefined : obj["unread"] === undefined || obj["unread"] === null ? undefined : BaboonJsonDecode.i32(obj["unread"]),
            obj["unreadDirect"] === undefined || obj["unreadDirect"] === null ? undefined : obj["unreadDirect"] === undefined || obj["unreadDirect"] === null ? undefined : BaboonJsonDecode.i32(obj["unreadDirect"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomEntry_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomEntry_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomEntry'
    public baboonTypeIdentifier() {
        return RoomEntry_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RoomEntry_JsonCodec())
    public static get instance(): RoomEntry_JsonCodec {
        return RoomEntry_JsonCodec.lazyInstance.value
    }
}