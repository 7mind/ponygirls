import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export class MarkReadRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _seq: number;

    constructor(room: string, seq: number) {
        this._room = room
        this._seq = seq
    }

    public get room(): string {
        return this._room;
    }
    public get seq(): number {
        return this._seq;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            seq: this._seq
        };
    }

    public with(overrides: {room?: string; seq?: number}): MarkReadRequest {
        return new MarkReadRequest(
            'room' in overrides ? overrides.room! : this._room,
            'seq' in overrides ? overrides.seq! : this._seq
        );
    }

    public static fromPlain(obj: {room: string; seq: number}): MarkReadRequest {
        return new MarkReadRequest(
            obj.room,
            obj.seq
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadRequest'
    public baboonTypeIdentifier() {
        return MarkReadRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return MarkReadRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return MarkReadRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return MarkReadRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): MarkReadRequest_JsonCodec {
        return MarkReadRequest_JsonCodec.instance
    }
}

export class MarkReadRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MarkReadRequest): unknown {
        if (this !== MarkReadRequest_JsonCodec.lazyInstance.value) {
          return MarkReadRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "seq": value.seq,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MarkReadRequest {
        if (this !== MarkReadRequest_JsonCodec .lazyInstance.value) {
            return MarkReadRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MarkReadRequest (
            obj["room"] as string,
            BaboonJsonDecode.i32(obj["seq"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadRequest'
    public baboonTypeIdentifier() {
        return MarkReadRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MarkReadRequest_JsonCodec())
    public static get instance(): MarkReadRequest_JsonCodec {
        return MarkReadRequest_JsonCodec.lazyInstance.value
    }
}