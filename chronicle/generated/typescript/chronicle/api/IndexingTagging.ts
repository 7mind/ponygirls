import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingTagging implements BaboonGeneratedLatest {
    private readonly _totalPassages: bigint;
    private readonly _taggedSessions: bigint;
    private readonly _totalTags: bigint;

    constructor(totalPassages: bigint, taggedSessions: bigint, totalTags: bigint) {
        this._totalPassages = totalPassages
        this._taggedSessions = taggedSessions
        this._totalTags = totalTags
    }

    public get totalPassages(): bigint {
        return this._totalPassages;
    }
    public get taggedSessions(): bigint {
        return this._taggedSessions;
    }
    public get totalTags(): bigint {
        return this._totalTags;
    }

    public toJSON(): Record<string, unknown> {
        return {
            totalPassages: this._totalPassages,
            taggedSessions: this._taggedSessions,
            totalTags: this._totalTags
        };
    }

    public with(overrides: {totalPassages?: bigint; taggedSessions?: bigint; totalTags?: bigint}): IndexingTagging {
        return new IndexingTagging(
            'totalPassages' in overrides ? overrides.totalPassages! : this._totalPassages,
            'taggedSessions' in overrides ? overrides.taggedSessions! : this._taggedSessions,
            'totalTags' in overrides ? overrides.totalTags! : this._totalTags
        );
    }

    public static fromPlain(obj: {totalPassages: bigint; taggedSessions: bigint; totalTags: bigint}): IndexingTagging {
        return new IndexingTagging(
            obj.totalPassages,
            obj.taggedSessions,
            obj.totalTags
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingTagging.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingTagging.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingTagging'
    public baboonTypeIdentifier() {
        return IndexingTagging.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingTagging.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingTagging.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingTagging.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingTagging_JsonCodec {
        return IndexingTagging_JsonCodec.instance
    }
    public static binCodec(): IndexingTagging_UEBACodec {
        return IndexingTagging_UEBACodec.instance
    }
}

export class IndexingTagging_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingTagging): unknown {
        if (this !== IndexingTagging_JsonCodec.lazyInstance.value) {
          return IndexingTagging_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "totalPassages": value.totalPassages.toString(),
            "taggedSessions": value.taggedSessions.toString(),
            "totalTags": value.totalTags.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingTagging {
        if (this !== IndexingTagging_JsonCodec .lazyInstance.value) {
            return IndexingTagging_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingTagging (
            BaboonJsonDecode.i64(obj["totalPassages"]),
            BaboonJsonDecode.i64(obj["taggedSessions"]),
            BaboonJsonDecode.i64(obj["totalTags"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingTagging_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingTagging_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingTagging'
    public baboonTypeIdentifier() {
        return IndexingTagging_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingTagging_JsonCodec())
    public static get instance(): IndexingTagging_JsonCodec {
        return IndexingTagging_JsonCodec.lazyInstance.value
    }
}

export class IndexingTagging_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingTagging, writer: BaboonBinWriter): void {
        if (this !== IndexingTagging_UEBACodec.lazyInstance.value) {
            IndexingTagging_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.totalPassages);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.taggedSessions);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.totalTags);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.totalPassages);
            BinTools.writeI64(writer, value.taggedSessions);
            BinTools.writeI64(writer, value.totalTags);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingTagging {
        if (this !== IndexingTagging_UEBACodec .lazyInstance.value) {
            return IndexingTagging_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const totalPassages = BinTools.readI64(reader);
        const taggedSessions = BinTools.readI64(reader);
        const totalTags = BinTools.readI64(reader);
        return new IndexingTagging(
            totalPassages,
            taggedSessions,
            totalTags,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingTagging_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingTagging_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingTagging'
    public baboonTypeIdentifier() {
        return IndexingTagging_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingTagging_UEBACodec())
    public static get instance(): IndexingTagging_UEBACodec {
        return IndexingTagging_UEBACodec.lazyInstance.value
    }
}