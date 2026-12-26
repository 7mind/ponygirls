import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {Participant, Participant_JsonCodec} from './Participant.js'
import {RoomInfo, RoomInfo_JsonCodec} from './RoomInfo.js'

export class JoinResult implements BaboonGeneratedLatest {
    private readonly _room: RoomInfo;
    private readonly _participant: Participant;
    private readonly _readSeq: number;
    private readonly _roster: Array<Participant>;

    constructor(room: RoomInfo, participant: Participant, readSeq: number, roster: Array<Participant>) {
        this._room = room
        this._participant = participant
        this._readSeq = readSeq
        this._roster = roster
    }

    public get room(): RoomInfo {
        return this._room;
    }
    public get participant(): Participant {
        return this._participant;
    }
    public get readSeq(): number {
        return this._readSeq;
    }
    public get roster(): Array<Participant> {
        return this._roster;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            participant: this._participant,
            readSeq: this._readSeq,
            roster: this._roster
        };
    }

    public with(overrides: {room?: RoomInfo; participant?: Participant; readSeq?: number; roster?: Array<Participant>}): JoinResult {
        return new JoinResult(
            'room' in overrides ? overrides.room! : this._room,
            'participant' in overrides ? overrides.participant! : this._participant,
            'readSeq' in overrides ? overrides.readSeq! : this._readSeq,
            'roster' in overrides ? overrides.roster! : this._roster
        );
    }

    public static fromPlain(obj: {room: RoomInfo; participant: Participant; readSeq: number; roster: Array<Participant>}): JoinResult {
        return new JoinResult(
            obj.room,
            obj.participant,
            obj.readSeq,
            obj.roster
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinResult'
    public baboonTypeIdentifier() {
        return JoinResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return JoinResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return JoinResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return JoinResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): JoinResult_JsonCodec {
        return JoinResult_JsonCodec.instance
    }
}

export class JoinResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JoinResult): unknown {
        if (this !== JoinResult_JsonCodec.lazyInstance.value) {
          return JoinResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": RoomInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.room),
            "participant": Participant_JsonCodec.instance.encode(BaboonCodecContext.Default, value.participant),
            "readSeq": value.readSeq,
            "roster": Array.from(value.roster).map(item => Participant_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JoinResult {
        if (this !== JoinResult_JsonCodec .lazyInstance.value) {
            return JoinResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JoinResult (
            RoomInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["room"]),
            Participant_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["participant"]),
            BaboonJsonDecode.i32(obj["readSeq"]),
            (obj["roster"] as unknown[]).map(item => Participant_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinResult'
    public baboonTypeIdentifier() {
        return JoinResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JoinResult_JsonCodec())
    public static get instance(): JoinResult_JsonCodec {
        return JoinResult_JsonCodec.lazyInstance.value
    }
}