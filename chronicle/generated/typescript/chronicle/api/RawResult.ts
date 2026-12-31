import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RawFile, RawFile_JsonCodec, RawFile_UEBACodec} from './RawFile.js'

export class RawResult implements BaboonGeneratedLatest {
    private readonly _files: Array<RawFile>;
    private readonly _revision: number;

    constructor(files: Array<RawFile>, revision: number) {
        this._files = files
        this._revision = revision
    }

    public get files(): Array<RawFile> {
        return this._files;
    }
    public get revision(): number {
        return this._revision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            files: this._files,
            revision: this._revision
        };
    }

    public with(overrides: {files?: Array<RawFile>; revision?: number}): RawResult {
        return new RawResult(
            'files' in overrides ? overrides.files! : this._files,
            'revision' in overrides ? overrides.revision! : this._revision
        );
    }

    public static fromPlain(obj: {files: Array<RawFile>; revision: number}): RawResult {
        return new RawResult(
            obj.files,
            obj.revision
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawResult'
    public baboonTypeIdentifier() {
        return RawResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RawResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RawResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RawResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RawResult_JsonCodec {
        return RawResult_JsonCodec.instance
    }
    public static binCodec(): RawResult_UEBACodec {
        return RawResult_UEBACodec.instance
    }
}

export class RawResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RawResult): unknown {
        if (this !== RawResult_JsonCodec.lazyInstance.value) {
          return RawResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "files": Array.from(value.files).map(item => RawFile_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "revision": value.revision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RawResult {
        if (this !== RawResult_JsonCodec .lazyInstance.value) {
            return RawResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RawResult (
            (obj["files"] as unknown[]).map(item => RawFile_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["revision"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawResult'
    public baboonTypeIdentifier() {
        return RawResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawResult_JsonCodec())
    public static get instance(): RawResult_JsonCodec {
        return RawResult_JsonCodec.lazyInstance.value
    }
}

export class RawResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RawResult, writer: BaboonBinWriter): void {
        if (this !== RawResult_UEBACodec.lazyInstance.value) {
            RawResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
            for (const item of value.files) {
                RawFile_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                RawFile_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, value.revision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RawResult {
        if (this !== RawResult_UEBACodec .lazyInstance.value) {
            return RawResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const files = Array.from({ length: BinTools.readCount(reader) }, () => RawFile_UEBACodec.instance.decode(ctx, reader));
        const revision = BinTools.readI32(reader);
        return new RawResult(
            files,
            revision,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawResult'
    public baboonTypeIdentifier() {
        return RawResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawResult_UEBACodec())
    public static get instance(): RawResult_UEBACodec {
        return RawResult_UEBACodec.lazyInstance.value
    }
}