import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ByteRange implements BaboonGeneratedLatest {
    private readonly _start: bigint;
    private readonly _endExclusive: bigint;

    constructor(start: bigint, endExclusive: bigint) {
        this._start = start
        this._endExclusive = endExclusive
    }

    public get start(): bigint {
        return this._start;
    }
    public get endExclusive(): bigint {
        return this._endExclusive;
    }

    public toJSON(): Record<string, unknown> {
        return {
            start: this._start,
            endExclusive: this._endExclusive
        };
    }

    public with(overrides: {start?: bigint; endExclusive?: bigint}): ByteRange {
        return new ByteRange(
            'start' in overrides ? overrides.start! : this._start,
            'endExclusive' in overrides ? overrides.endExclusive! : this._endExclusive
        );
    }

    public static fromPlain(obj: {start: bigint; endExclusive: bigint}): ByteRange {
        return new ByteRange(
            obj.start,
            obj.endExclusive
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ByteRange.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ByteRange.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ByteRange'
    public baboonTypeIdentifier() {
        return ByteRange.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ByteRange.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ByteRange.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ByteRange.BaboonMinReaderVersions
    }
    public static jsonCodec(): ByteRange_JsonCodec {
        return ByteRange_JsonCodec.instance
    }
    public static binCodec(): ByteRange_UEBACodec {
        return ByteRange_UEBACodec.instance
    }
}

export class ByteRange_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ByteRange): unknown {
        if (this !== ByteRange_JsonCodec.lazyInstance.value) {
          return ByteRange_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "start": value.start.toString(),
            "endExclusive": value.endExclusive.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ByteRange {
        if (this !== ByteRange_JsonCodec .lazyInstance.value) {
            return ByteRange_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ByteRange (
            BaboonJsonDecode.i64(obj["start"]),
            BaboonJsonDecode.i64(obj["endExclusive"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ByteRange_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ByteRange_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ByteRange'
    public baboonTypeIdentifier() {
        return ByteRange_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ByteRange_JsonCodec())
    public static get instance(): ByteRange_JsonCodec {
        return ByteRange_JsonCodec.lazyInstance.value
    }
}

export class ByteRange_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ByteRange, writer: BaboonBinWriter): void {
        if (this !== ByteRange_UEBACodec.lazyInstance.value) {
            ByteRange_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.start);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.endExclusive);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.start);
            BinTools.writeI64(writer, value.endExclusive);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ByteRange {
        if (this !== ByteRange_UEBACodec .lazyInstance.value) {
            return ByteRange_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const start = BinTools.readI64(reader);
        const endExclusive = BinTools.readI64(reader);
        return new ByteRange(
            start,
            endExclusive,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ByteRange_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ByteRange_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ByteRange'
    public baboonTypeIdentifier() {
        return ByteRange_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ByteRange_UEBACodec())
    public static get instance(): ByteRange_UEBACodec {
        return ByteRange_UEBACodec.lazyInstance.value
    }
}