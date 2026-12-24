import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export class FindMark implements BaboonGeneratedLatest {
    private readonly _start: number;
    private readonly _end: number;

    constructor(start: number, end: number) {
        this._start = start
        this._end = end
    }

    public get start(): number {
        return this._start;
    }
    public get end(): number {
        return this._end;
    }

    public toJSON(): Record<string, unknown> {
        return {
            start: this._start,
            end: this._end
        };
    }

    public with(overrides: {start?: number; end?: number}): FindMark {
        return new FindMark(
            'start' in overrides ? overrides.start! : this._start,
            'end' in overrides ? overrides.end! : this._end
        );
    }

    public static fromPlain(obj: {start: number; end: number}): FindMark {
        return new FindMark(
            obj.start,
            obj.end
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindMark.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindMark.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindMark'
    public baboonTypeIdentifier() {
        return FindMark.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindMark.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindMark.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return FindMark.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindMark_JsonCodec {
        return FindMark_JsonCodec.instance
    }
}

export class FindMark_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindMark): unknown {
        if (this !== FindMark_JsonCodec.lazyInstance.value) {
          return FindMark_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "start": value.start,
            "end": value.end,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindMark {
        if (this !== FindMark_JsonCodec .lazyInstance.value) {
            return FindMark_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindMark (
            BaboonJsonDecode.i32(obj["start"]),
            BaboonJsonDecode.i32(obj["end"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindMark_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindMark_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindMark'
    public baboonTypeIdentifier() {
        return FindMark_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindMark_JsonCodec())
    public static get instance(): FindMark_JsonCodec {
        return FindMark_JsonCodec.lazyInstance.value
    }
}