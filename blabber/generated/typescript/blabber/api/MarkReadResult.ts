import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export class MarkReadResult implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _readSeq: number;

    constructor(room: string, readSeq: number) {
        this._room = room
        this._readSeq = readSeq
    }

    public get room(): string {
        return this._room;
    }
    public get readSeq(): number {
        return this._readSeq;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            readSeq: this._readSeq
        };
    }

    public with(overrides: {room?: string; readSeq?: number}): MarkReadResult {
        return new MarkReadResult(
            'room' in overrides ? overrides.room! : this._room,
            'readSeq' in overrides ? overrides.readSeq! : this._readSeq
        );
    }

    public static fromPlain(obj: {room: string; readSeq: number}): MarkReadResult {
        return new MarkReadResult(
            obj.room,
            obj.readSeq
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadResult'
    public baboonTypeIdentifier() {
        return MarkReadResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return MarkReadResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return MarkReadResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return MarkReadResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): MarkReadResult_JsonCodec {
        return MarkReadResult_JsonCodec.instance
    }
}

export class MarkReadResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MarkReadResult): unknown {
        if (this !== MarkReadResult_JsonCodec.lazyInstance.value) {
          return MarkReadResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "readSeq": value.readSeq,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MarkReadResult {
        if (this !== MarkReadResult_JsonCodec .lazyInstance.value) {
            return MarkReadResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MarkReadResult (
            obj["room"] as string,
            BaboonJsonDecode.i32(obj["readSeq"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadResult'
    public baboonTypeIdentifier() {
        return MarkReadResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MarkReadResult_JsonCodec())
    public static get instance(): MarkReadResult_JsonCodec {
        return MarkReadResult_JsonCodec.lazyInstance.value
    }
}