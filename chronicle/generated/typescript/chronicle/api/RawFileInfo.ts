import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RawFileInfo implements BaboonGeneratedLatest {
    private readonly _index: number;
    private readonly _path: string;
    private readonly _sha256: string;
    private readonly _bytes: bigint;

    constructor(index: number, path: string, sha256: string, bytes: bigint) {
        this._index = index
        this._path = path
        this._sha256 = sha256
        this._bytes = bytes
    }

    public get index(): number {
        return this._index;
    }
    public get path(): string {
        return this._path;
    }
    public get sha256(): string {
        return this._sha256;
    }
    public get bytes(): bigint {
        return this._bytes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            index: this._index,
            path: this._path,
            sha256: this._sha256,
            bytes: this._bytes
        };
    }

    public with(overrides: {index?: number; path?: string; sha256?: string; bytes?: bigint}): RawFileInfo {
        return new RawFileInfo(
            'index' in overrides ? overrides.index! : this._index,
            'path' in overrides ? overrides.path! : this._path,
            'sha256' in overrides ? overrides.sha256! : this._sha256,
            'bytes' in overrides ? overrides.bytes! : this._bytes
        );
    }

    public static fromPlain(obj: {index: number; path: string; sha256: string; bytes: bigint}): RawFileInfo {
        return new RawFileInfo(
            obj.index,
            obj.path,
            obj.sha256,
            obj.bytes
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawFileInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawFileInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawFileInfo'
    public baboonTypeIdentifier() {
        return RawFileInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RawFileInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RawFileInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RawFileInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): RawFileInfo_JsonCodec {
        return RawFileInfo_JsonCodec.instance
    }
    public static binCodec(): RawFileInfo_UEBACodec {
        return RawFileInfo_UEBACodec.instance
    }
}

export class RawFileInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RawFileInfo): unknown {
        if (this !== RawFileInfo_JsonCodec.lazyInstance.value) {
          return RawFileInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "index": value.index,
            "path": value.path,
            "sha256": value.sha256,
            "bytes": value.bytes.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RawFileInfo {
        if (this !== RawFileInfo_JsonCodec .lazyInstance.value) {
            return RawFileInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RawFileInfo (
            BaboonJsonDecode.i32(obj["index"]),
            obj["path"] as string,
            obj["sha256"] as string,
            BaboonJsonDecode.i64(obj["bytes"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawFileInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawFileInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawFileInfo'
    public baboonTypeIdentifier() {
        return RawFileInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawFileInfo_JsonCodec())
    public static get instance(): RawFileInfo_JsonCodec {
        return RawFileInfo_JsonCodec.lazyInstance.value
    }
}

export class RawFileInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RawFileInfo, writer: BaboonBinWriter): void {
        if (this !== RawFileInfo_UEBACodec.lazyInstance.value) {
            RawFileInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.index);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.sha256);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.bytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.index);
            BinTools.writeString(writer, value.path);
            BinTools.writeString(writer, value.sha256);
            BinTools.writeI64(writer, value.bytes);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RawFileInfo {
        if (this !== RawFileInfo_UEBACodec .lazyInstance.value) {
            return RawFileInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const index = BinTools.readI32(reader);
        const path = BinTools.readString(reader);
        const sha256 = BinTools.readString(reader);
        const bytes = BinTools.readI64(reader);
        return new RawFileInfo(
            index,
            path,
            sha256,
            bytes,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawFileInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawFileInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawFileInfo'
    public baboonTypeIdentifier() {
        return RawFileInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawFileInfo_UEBACodec())
    public static get instance(): RawFileInfo_UEBACodec {
        return RawFileInfo_UEBACodec.lazyInstance.value
    }
}