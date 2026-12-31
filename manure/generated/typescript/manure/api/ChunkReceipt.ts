import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ChunkReceipt implements BaboonGeneratedLatest {
    private readonly _path: string;
    private readonly _offset: bigint;
    private readonly _length: number;
    private readonly _receivedBytes: bigint;

    constructor(path: string, offset: bigint, length: number, receivedBytes: bigint) {
        this._path = path
        this._offset = offset
        this._length = length
        this._receivedBytes = receivedBytes
    }

    public get path(): string {
        return this._path;
    }
    public get offset(): bigint {
        return this._offset;
    }
    public get length(): number {
        return this._length;
    }
    public get receivedBytes(): bigint {
        return this._receivedBytes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path,
            offset: this._offset,
            length: this._length,
            receivedBytes: this._receivedBytes
        };
    }

    public with(overrides: {path?: string; offset?: bigint; length?: number; receivedBytes?: bigint}): ChunkReceipt {
        return new ChunkReceipt(
            'path' in overrides ? overrides.path! : this._path,
            'offset' in overrides ? overrides.offset! : this._offset,
            'length' in overrides ? overrides.length! : this._length,
            'receivedBytes' in overrides ? overrides.receivedBytes! : this._receivedBytes
        );
    }

    public static fromPlain(obj: {path: string; offset: bigint; length: number; receivedBytes: bigint}): ChunkReceipt {
        return new ChunkReceipt(
            obj.path,
            obj.offset,
            obj.length,
            obj.receivedBytes
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChunkReceipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ChunkReceipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ChunkReceipt'
    public baboonTypeIdentifier() {
        return ChunkReceipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ChunkReceipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ChunkReceipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ChunkReceipt.BaboonMinReaderVersions
    }
    public static jsonCodec(): ChunkReceipt_JsonCodec {
        return ChunkReceipt_JsonCodec.instance
    }
    public static binCodec(): ChunkReceipt_UEBACodec {
        return ChunkReceipt_UEBACodec.instance
    }
}

export class ChunkReceipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ChunkReceipt): unknown {
        if (this !== ChunkReceipt_JsonCodec.lazyInstance.value) {
          return ChunkReceipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
            "offset": value.offset.toString(),
            "length": value.length,
            "receivedBytes": value.receivedBytes.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ChunkReceipt {
        if (this !== ChunkReceipt_JsonCodec .lazyInstance.value) {
            return ChunkReceipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ChunkReceipt (
            obj["path"] as string,
            BaboonJsonDecode.i64(obj["offset"]),
            BaboonJsonDecode.i32(obj["length"]),
            BaboonJsonDecode.i64(obj["receivedBytes"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChunkReceipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ChunkReceipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ChunkReceipt'
    public baboonTypeIdentifier() {
        return ChunkReceipt_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChunkReceipt_JsonCodec())
    public static get instance(): ChunkReceipt_JsonCodec {
        return ChunkReceipt_JsonCodec.lazyInstance.value
    }
}

export class ChunkReceipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ChunkReceipt, writer: BaboonBinWriter): void {
        if (this !== ChunkReceipt_UEBACodec.lazyInstance.value) {
            ChunkReceipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.path);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.length);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.receivedBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.path);
            BinTools.writeI64(writer, value.offset);
            BinTools.writeI32(writer, value.length);
            BinTools.writeI64(writer, value.receivedBytes);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ChunkReceipt {
        if (this !== ChunkReceipt_UEBACodec .lazyInstance.value) {
            return ChunkReceipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const offset = BinTools.readI64(reader);
        const length = BinTools.readI32(reader);
        const receivedBytes = BinTools.readI64(reader);
        return new ChunkReceipt(
            path,
            offset,
            length,
            receivedBytes,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ChunkReceipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ChunkReceipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ChunkReceipt'
    public baboonTypeIdentifier() {
        return ChunkReceipt_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ChunkReceipt_UEBACodec())
    public static get instance(): ChunkReceipt_UEBACodec {
        return ChunkReceipt_UEBACodec.lazyInstance.value
    }
}