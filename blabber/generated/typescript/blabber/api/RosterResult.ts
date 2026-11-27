import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Participant, Participant_JsonCodec} from './Participant.js'
import {RoomInfo, RoomInfo_JsonCodec} from './RoomInfo.js'

export class RosterResult implements BaboonGeneratedLatest {
    private readonly _room: RoomInfo;
    private readonly _participants: Array<Participant>;

    constructor(room: RoomInfo, participants: Array<Participant>) {
        this._room = room
        this._participants = participants
    }

    public get room(): RoomInfo {
        return this._room;
    }
    public get participants(): Array<Participant> {
        return this._participants;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            participants: this._participants
        };
    }

    public with(overrides: {room?: RoomInfo; participants?: Array<Participant>}): RosterResult {
        return new RosterResult(
            'room' in overrides ? overrides.room! : this._room,
            'participants' in overrides ? overrides.participants! : this._participants
        );
    }

    public static fromPlain(obj: {room: RoomInfo; participants: Array<Participant>}): RosterResult {
        return new RosterResult(
            obj.room,
            obj.participants
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RosterResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterResult'
    public baboonTypeIdentifier() {
        return RosterResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RosterResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RosterResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RosterResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RosterResult_JsonCodec {
        return RosterResult_JsonCodec.instance
    }
}

export class RosterResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RosterResult): unknown {
        if (this !== RosterResult_JsonCodec.lazyInstance.value) {
          return RosterResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": RoomInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.room),
            "participants": Array.from(value.participants).map(item => Participant_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RosterResult {
        if (this !== RosterResult_JsonCodec .lazyInstance.value) {
            return RosterResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RosterResult (
            RoomInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["room"]),
            (obj["participants"] as unknown[]).map(item => Participant_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RosterResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RosterResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RosterResult'
    public baboonTypeIdentifier() {
        return RosterResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RosterResult_JsonCodec())
    public static get instance(): RosterResult_JsonCodec {
        return RosterResult_JsonCodec.lazyInstance.value
    }
}