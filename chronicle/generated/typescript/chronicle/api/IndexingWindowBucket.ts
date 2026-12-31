import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingWindowBucket implements BaboonGeneratedLatest {
    private readonly _label: string;
    private readonly _done: bigint;
    private readonly _queued: bigint;

    constructor(label: string, done: bigint, queued: bigint) {
        this._label = label
        this._done = done
        this._queued = queued
    }

    public get label(): string {
        return this._label;
    }
    public get done(): bigint {
        return this._done;
    }
    public get queued(): bigint {
        return this._queued;
    }

    public toJSON(): Record<string, unknown> {
        return {
            label: this._label,
            done: this._done,
            queued: this._queued
        };
    }

    public with(overrides: {label?: string; done?: bigint; queued?: bigint}): IndexingWindowBucket {
        return new IndexingWindowBucket(
            'label' in overrides ? overrides.label! : this._label,
            'done' in overrides ? overrides.done! : this._done,
            'queued' in overrides ? overrides.queued! : this._queued
        );
    }

    public static fromPlain(obj: {label: string; done: bigint; queued: bigint}): IndexingWindowBucket {
        return new IndexingWindowBucket(
            obj.label,
            obj.done,
            obj.queued
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingWindowBucket.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingWindowBucket.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingWindowBucket'
    public baboonTypeIdentifier() {
        return IndexingWindowBucket.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingWindowBucket.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingWindowBucket.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingWindowBucket.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingWindowBucket_JsonCodec {
        return IndexingWindowBucket_JsonCodec.instance
    }
    public static binCodec(): IndexingWindowBucket_UEBACodec {
        return IndexingWindowBucket_UEBACodec.instance
    }
}

export class IndexingWindowBucket_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingWindowBucket): unknown {
        if (this !== IndexingWindowBucket_JsonCodec.lazyInstance.value) {
          return IndexingWindowBucket_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "label": value.label,
            "done": value.done.toString(),
            "queued": value.queued.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingWindowBucket {
        if (this !== IndexingWindowBucket_JsonCodec .lazyInstance.value) {
            return IndexingWindowBucket_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingWindowBucket (
            obj["label"] as string,
            BaboonJsonDecode.i64(obj["done"]),
            BaboonJsonDecode.i64(obj["queued"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingWindowBucket_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingWindowBucket_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingWindowBucket'
    public baboonTypeIdentifier() {
        return IndexingWindowBucket_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingWindowBucket_JsonCodec())
    public static get instance(): IndexingWindowBucket_JsonCodec {
        return IndexingWindowBucket_JsonCodec.lazyInstance.value
    }
}

export class IndexingWindowBucket_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingWindowBucket, writer: BaboonBinWriter): void {
        if (this !== IndexingWindowBucket_UEBACodec.lazyInstance.value) {
            IndexingWindowBucket_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.label);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.done);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.queued);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.label);
            BinTools.writeI64(writer, value.done);
            BinTools.writeI64(writer, value.queued);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingWindowBucket {
        if (this !== IndexingWindowBucket_UEBACodec .lazyInstance.value) {
            return IndexingWindowBucket_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const label = BinTools.readString(reader);
        const done = BinTools.readI64(reader);
        const queued = BinTools.readI64(reader);
        return new IndexingWindowBucket(
            label,
            done,
            queued,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingWindowBucket_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingWindowBucket_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingWindowBucket'
    public baboonTypeIdentifier() {
        return IndexingWindowBucket_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingWindowBucket_UEBACodec())
    public static get instance(): IndexingWindowBucket_UEBACodec {
        return IndexingWindowBucket_UEBACodec.lazyInstance.value
    }
}