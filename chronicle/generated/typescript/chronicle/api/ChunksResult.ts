import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Chunk, Chunk_JsonCodec, Chunk_UEBACodec} from './Chunk.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'

export class ChunksResult implements BaboonGeneratedLatest {
    private readonly _chunks: Array<Chunk>;
    private readonly _total: number;
    private readonly _offset: number;
    private readonly _view: ContentView;

    constructor(chunks: Array<Chunk>, total: number, offset: number, view: ContentView) {
        this._chunks = chunks
        this._total = total
        this._offset = offset
        this._view = view
    }

    public get chunks(): Array<Chunk> {
        return this._chunks;
    }
    public get total(): number {
        return this._total;
    }
    public get offset(): number {
        return this._offset;
    }
    public get view(): ContentView {
        return this._view;
    }

    public toJSON(): Record<string, unknown> {
        return {
            chunks: this._chunks,
            total: this._total,
            offset: this._offset,
            view: this._view
        };
    }

    public with(overrides: {chunks?: Array<Chunk>; total?: number; offset?: number; view?: ContentView}): ChunksResult {
        return new ChunksResult(
            'chunks' in overrides ? overrides.chunks! : this._chunks,
            'total' in overrides ? overrides.total! : this._total,
            'offset' in overrides ? overrides.offset! : this._offset,
            'view' in overrides ? overrides.view! : this._view
        );
    }

    public static fromPlain(obj: {chunks: Array<Chunk>; total: number; offset: number; view: ContentView}): ChunksResult {
        return new ChunksResult(
            obj.chunks,
            obj.total,
            obj.offset,
            obj.view
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ChunksResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ChunksResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ChunksResult'
    public baboonTypeIdentifier() {
        return ChunksResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ChunksResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ChunksResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ChunksResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ChunksResult_JsonCodec {
        return ChunksResult_JsonCodec.instance
    }
    public static binCodec(): ChunksResult_UEBACodec {
        return ChunksResult_UEBACodec.instance
    }
}

export class ChunksResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ChunksResult): unknown {
        if (this !== ChunksResult_JsonCodec.lazyInstance.value) {
          return ChunksResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "chunks": Array.from(value.chunks).map(item => Chunk_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total,
            "offset": value.offset,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ChunksResult {
        if (this !== ChunksResult_JsonCodec .lazyInstance.value) {
            return ChunksResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ChunksResult (
            (obj["chunks"] as unknown[]).map(item => Chunk_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["total"]),
            BaboonJsonDecode.i32(obj["offset"]),
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ChunksResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ChunksResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ChunksResult'
    public baboonTypeIdentifier() {
        return ChunksResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChunksResult_JsonCodec())
    public static get instance(): ChunksResult_JsonCodec {
        return ChunksResult_JsonCodec.lazyInstance.value
    }
}

export class ChunksResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ChunksResult, writer: BaboonBinWriter): void {
        if (this !== ChunksResult_UEBACodec.lazyInstance.value) {
            ChunksResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.chunks).length);
            for (const item of value.chunks) {
                Chunk_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.chunks).length);
            for (const item of value.chunks) {
                Chunk_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, value.total);
            BinTools.writeI32(writer, value.offset);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ChunksResult {
        if (this !== ChunksResult_UEBACodec .lazyInstance.value) {
            return ChunksResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const chunks = Array.from({ length: BinTools.readCount(reader) }, () => Chunk_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI32(reader);
        const offset = BinTools.readI32(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        return new ChunksResult(
            chunks,
            total,
            offset,
            view,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ChunksResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ChunksResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ChunksResult'
    public baboonTypeIdentifier() {
        return ChunksResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChunksResult_UEBACodec())
    public static get instance(): ChunksResult_UEBACodec {
        return ChunksResult_UEBACodec.lazyInstance.value
    }
}