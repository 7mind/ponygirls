import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {RoomInfo, RoomInfo_JsonCodec} from './RoomInfo.js'

export class ArchiveResult implements BaboonGeneratedLatest {
    private readonly _room: RoomInfo;

    constructor(room: RoomInfo) {
        this._room = room
    }

    public get room(): RoomInfo {
        return this._room;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room
        };
    }

    public with(overrides: {room?: RoomInfo}): ArchiveResult {
        return new ArchiveResult(
            'room' in overrides ? overrides.room! : this._room
        );
    }

    public static fromPlain(obj: {room: RoomInfo}): ArchiveResult {
        return new ArchiveResult(
            obj.room
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ArchiveResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return ArchiveResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#ArchiveResult'
    public baboonTypeIdentifier() {
        return ArchiveResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return ArchiveResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return ArchiveResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveResult_JsonCodec {
        return ArchiveResult_JsonCodec.instance
    }
}

export class ArchiveResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveResult): unknown {
        if (this !== ArchiveResult_JsonCodec.lazyInstance.value) {
          return ArchiveResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": RoomInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.room),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveResult {
        if (this !== ArchiveResult_JsonCodec .lazyInstance.value) {
            return ArchiveResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveResult (
            RoomInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["room"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ArchiveResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return ArchiveResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#ArchiveResult'
    public baboonTypeIdentifier() {
        return ArchiveResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveResult_JsonCodec())
    public static get instance(): ArchiveResult_JsonCodec {
        return ArchiveResult_JsonCodec.lazyInstance.value
    }
}