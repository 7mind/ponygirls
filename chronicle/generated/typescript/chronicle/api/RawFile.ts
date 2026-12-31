import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RawFile implements BaboonGeneratedLatest {
    private readonly _path: string;
    private readonly _sha256: string;
    private readonly _content: string;

    constructor(path: string, sha256: string, content: string) {
        this._path = path
        this._sha256 = sha256
        this._content = content
    }

    public get path(): string {
        return this._path;
    }
    public get sha256(): string {
        return this._sha256;
    }
    public get content(): string {
        return this._content;
    }

    public toJSON(): Record<string, unknown> {
        return {
            path: this._path,
            sha256: this._sha256,
            content: this._content
        };
    }

    public with(overrides: {path?: string; sha256?: string; content?: string}): RawFile {
        return new RawFile(
            'path' in overrides ? overrides.path! : this._path,
            'sha256' in overrides ? overrides.sha256! : this._sha256,
            'content' in overrides ? overrides.content! : this._content
        );
    }

    public static fromPlain(obj: {path: string; sha256: string; content: string}): RawFile {
        return new RawFile(
            obj.path,
            obj.sha256,
            obj.content
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawFile.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawFile.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawFile'
    public baboonTypeIdentifier() {
        return RawFile.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RawFile.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RawFile.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RawFile.BaboonMinReaderVersions
    }
    public static jsonCodec(): RawFile_JsonCodec {
        return RawFile_JsonCodec.instance
    }
    public static binCodec(): RawFile_UEBACodec {
        return RawFile_UEBACodec.instance
    }
}

export class RawFile_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RawFile): unknown {
        if (this !== RawFile_JsonCodec.lazyInstance.value) {
          return RawFile_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "path": value.path,
            "sha256": value.sha256,
            "content": value.content,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RawFile {
        if (this !== RawFile_JsonCodec .lazyInstance.value) {
            return RawFile_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RawFile (
            obj["path"] as string,
            obj["sha256"] as string,
            obj["content"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawFile_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawFile_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawFile'
    public baboonTypeIdentifier() {
        return RawFile_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawFile_JsonCodec())
    public static get instance(): RawFile_JsonCodec {
        return RawFile_JsonCodec.lazyInstance.value
    }
}

export class RawFile_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RawFile, writer: BaboonBinWriter): void {
        if (this !== RawFile_UEBACodec.lazyInstance.value) {
            RawFile_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.content);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.path);
            BinTools.writeString(writer, value.sha256);
            BinTools.writeString(writer, value.content);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RawFile {
        if (this !== RawFile_UEBACodec .lazyInstance.value) {
            return RawFile_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const path = BinTools.readString(reader);
        const sha256 = BinTools.readString(reader);
        const content = BinTools.readString(reader);
        return new RawFile(
            path,
            sha256,
            content,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawFile_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawFile_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawFile'
    public baboonTypeIdentifier() {
        return RawFile_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawFile_UEBACodec())
    public static get instance(): RawFile_UEBACodec {
        return RawFile_UEBACodec.lazyInstance.value
    }
}