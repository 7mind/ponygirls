import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class IndexReading implements BaboonGeneratedLatest {
    private readonly _minute: string;
    private readonly _sources: bigint;
    private readonly _embedded: bigint;
    private readonly _pending: bigint;
    private readonly _failed: bigint;

    constructor(minute: string, sources: bigint, embedded: bigint, pending: bigint, failed: bigint) {
        this._minute = minute
        this._sources = sources
        this._embedded = embedded
        this._pending = pending
        this._failed = failed
    }

    public get minute(): string {
        return this._minute;
    }
    public get sources(): bigint {
        return this._sources;
    }
    public get embedded(): bigint {
        return this._embedded;
    }
    public get pending(): bigint {
        return this._pending;
    }
    public get failed(): bigint {
        return this._failed;
    }

    public toJSON(): Record<string, unknown> {
        return {
            minute: this._minute,
            sources: this._sources,
            embedded: this._embedded,
            pending: this._pending,
            failed: this._failed
        };
    }

    public with(overrides: {minute?: string; sources?: bigint; embedded?: bigint; pending?: bigint; failed?: bigint}): IndexReading {
        return new IndexReading(
            'minute' in overrides ? overrides.minute! : this._minute,
            'sources' in overrides ? overrides.sources! : this._sources,
            'embedded' in overrides ? overrides.embedded! : this._embedded,
            'pending' in overrides ? overrides.pending! : this._pending,
            'failed' in overrides ? overrides.failed! : this._failed
        );
    }

    public static fromPlain(obj: {minute: string; sources: bigint; embedded: bigint; pending: bigint; failed: bigint}): IndexReading {
        return new IndexReading(
            obj.minute,
            obj.sources,
            obj.embedded,
            obj.pending,
            obj.failed
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexReading.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return IndexReading.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#IndexReading'
    public baboonTypeIdentifier() {
        return IndexReading.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IndexReading.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IndexReading.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IndexReading.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexReading_JsonCodec {
        return IndexReading_JsonCodec.instance
    }
    public static binCodec(): IndexReading_UEBACodec {
        return IndexReading_UEBACodec.instance
    }
}

export class IndexReading_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexReading): unknown {
        if (this !== IndexReading_JsonCodec.lazyInstance.value) {
          return IndexReading_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "minute": value.minute,
            "sources": value.sources.toString(),
            "embedded": value.embedded.toString(),
            "pending": value.pending.toString(),
            "failed": value.failed.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexReading {
        if (this !== IndexReading_JsonCodec .lazyInstance.value) {
            return IndexReading_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexReading (
            obj["minute"] as string,
            BaboonJsonDecode.i64(obj["sources"]),
            BaboonJsonDecode.i64(obj["embedded"]),
            BaboonJsonDecode.i64(obj["pending"]),
            BaboonJsonDecode.i64(obj["failed"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexReading_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return IndexReading_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#IndexReading'
    public baboonTypeIdentifier() {
        return IndexReading_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexReading_JsonCodec())
    public static get instance(): IndexReading_JsonCodec {
        return IndexReading_JsonCodec.lazyInstance.value
    }
}

export class IndexReading_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexReading, writer: BaboonBinWriter): void {
        if (this !== IndexReading_UEBACodec.lazyInstance.value) {
            IndexReading_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.minute);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.sources);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.embedded);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.pending);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.failed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.minute);
            BinTools.writeI64(writer, value.sources);
            BinTools.writeI64(writer, value.embedded);
            BinTools.writeI64(writer, value.pending);
            BinTools.writeI64(writer, value.failed);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexReading {
        if (this !== IndexReading_UEBACodec .lazyInstance.value) {
            return IndexReading_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const minute = BinTools.readString(reader);
        const sources = BinTools.readI64(reader);
        const embedded = BinTools.readI64(reader);
        const pending = BinTools.readI64(reader);
        const failed = BinTools.readI64(reader);
        return new IndexReading(
            minute,
            sources,
            embedded,
            pending,
            failed,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IndexReading_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return IndexReading_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#IndexReading'
    public baboonTypeIdentifier() {
        return IndexReading_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexReading_UEBACodec())
    public static get instance(): IndexReading_UEBACodec {
        return IndexReading_UEBACodec.lazyInstance.value
    }
}