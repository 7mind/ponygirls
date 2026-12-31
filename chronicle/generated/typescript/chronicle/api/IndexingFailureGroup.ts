import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingFailureGroup implements BaboonGeneratedLatest {
    private readonly _stage: string;
    private readonly _error: string;
    private readonly _count: bigint;

    constructor(stage: string, error: string, count: bigint) {
        this._stage = stage
        this._error = error
        this._count = count
    }

    public get stage(): string {
        return this._stage;
    }
    public get error(): string {
        return this._error;
    }
    public get count(): bigint {
        return this._count;
    }

    public toJSON(): Record<string, unknown> {
        return {
            stage: this._stage,
            error: this._error,
            count: this._count
        };
    }

    public with(overrides: {stage?: string; error?: string; count?: bigint}): IndexingFailureGroup {
        return new IndexingFailureGroup(
            'stage' in overrides ? overrides.stage! : this._stage,
            'error' in overrides ? overrides.error! : this._error,
            'count' in overrides ? overrides.count! : this._count
        );
    }

    public static fromPlain(obj: {stage: string; error: string; count: bigint}): IndexingFailureGroup {
        return new IndexingFailureGroup(
            obj.stage,
            obj.error,
            obj.count
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingFailureGroup.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingFailureGroup.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingFailureGroup'
    public baboonTypeIdentifier() {
        return IndexingFailureGroup.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingFailureGroup.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingFailureGroup.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingFailureGroup.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingFailureGroup_JsonCodec {
        return IndexingFailureGroup_JsonCodec.instance
    }
    public static binCodec(): IndexingFailureGroup_UEBACodec {
        return IndexingFailureGroup_UEBACodec.instance
    }
}

export class IndexingFailureGroup_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingFailureGroup): unknown {
        if (this !== IndexingFailureGroup_JsonCodec.lazyInstance.value) {
          return IndexingFailureGroup_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "stage": value.stage,
            "error": value.error,
            "count": value.count.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingFailureGroup {
        if (this !== IndexingFailureGroup_JsonCodec .lazyInstance.value) {
            return IndexingFailureGroup_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingFailureGroup (
            obj["stage"] as string,
            obj["error"] as string,
            BaboonJsonDecode.i64(obj["count"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingFailureGroup_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingFailureGroup_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingFailureGroup'
    public baboonTypeIdentifier() {
        return IndexingFailureGroup_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingFailureGroup_JsonCodec())
    public static get instance(): IndexingFailureGroup_JsonCodec {
        return IndexingFailureGroup_JsonCodec.lazyInstance.value
    }
}

export class IndexingFailureGroup_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingFailureGroup, writer: BaboonBinWriter): void {
        if (this !== IndexingFailureGroup_UEBACodec.lazyInstance.value) {
            IndexingFailureGroup_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.stage);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.error);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.count);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.stage);
            BinTools.writeString(writer, value.error);
            BinTools.writeI64(writer, value.count);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingFailureGroup {
        if (this !== IndexingFailureGroup_UEBACodec .lazyInstance.value) {
            return IndexingFailureGroup_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const stage = BinTools.readString(reader);
        const error = BinTools.readString(reader);
        const count = BinTools.readI64(reader);
        return new IndexingFailureGroup(
            stage,
            error,
            count,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingFailureGroup_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingFailureGroup_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingFailureGroup'
    public baboonTypeIdentifier() {
        return IndexingFailureGroup_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingFailureGroup_UEBACodec())
    public static get instance(): IndexingFailureGroup_UEBACodec {
        return IndexingFailureGroup_UEBACodec.lazyInstance.value
    }
}