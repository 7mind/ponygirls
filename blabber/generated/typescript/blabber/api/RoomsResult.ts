import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {RoomEntry, RoomEntry_JsonCodec} from './RoomEntry.js'

export class RoomsResult implements BaboonGeneratedLatest {
    private readonly _rooms: Array<RoomEntry>;

    constructor(rooms: Array<RoomEntry>) {
        this._rooms = rooms
    }

    public get rooms(): Array<RoomEntry> {
        return this._rooms;
    }

    public toJSON(): Record<string, unknown> {
        return {
            rooms: this._rooms
        };
    }

    public with(overrides: {rooms?: Array<RoomEntry>}): RoomsResult {
        return new RoomsResult(
            'rooms' in overrides ? overrides.rooms! : this._rooms
        );
    }

    public static fromPlain(obj: {rooms: Array<RoomEntry>}): RoomsResult {
        return new RoomsResult(
            obj.rooms
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomsResult'
    public baboonTypeIdentifier() {
        return RoomsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return RoomsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return RoomsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return RoomsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RoomsResult_JsonCodec {
        return RoomsResult_JsonCodec.instance
    }
}

export class RoomsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RoomsResult): unknown {
        if (this !== RoomsResult_JsonCodec.lazyInstance.value) {
          return RoomsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "rooms": Array.from(value.rooms).map(item => RoomEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RoomsResult {
        if (this !== RoomsResult_JsonCodec .lazyInstance.value) {
            return RoomsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RoomsResult (
            (obj["rooms"] as unknown[]).map(item => RoomEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RoomsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return RoomsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#RoomsResult'
    public baboonTypeIdentifier() {
        return RoomsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RoomsResult_JsonCodec())
    public static get instance(): RoomsResult_JsonCodec {
        return RoomsResult_JsonCodec.lazyInstance.value
    }
}