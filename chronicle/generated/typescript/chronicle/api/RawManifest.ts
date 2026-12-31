import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RawFileInfo, RawFileInfo_JsonCodec, RawFileInfo_UEBACodec} from './RawFileInfo.js'

export class RawManifest implements BaboonGeneratedLatest {
    private readonly _sessionId: string;
    private readonly _revision: number;
    private readonly _files: Array<RawFileInfo>;

    constructor(sessionId: string, revision: number, files: Array<RawFileInfo>) {
        this._sessionId = sessionId
        this._revision = revision
        this._files = files
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get revision(): number {
        return this._revision;
    }
    public get files(): Array<RawFileInfo> {
        return this._files;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            revision: this._revision,
            files: this._files
        };
    }

    public with(overrides: {sessionId?: string; revision?: number; files?: Array<RawFileInfo>}): RawManifest {
        return new RawManifest(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'revision' in overrides ? overrides.revision! : this._revision,
            'files' in overrides ? overrides.files! : this._files
        );
    }

    public static fromPlain(obj: {sessionId: string; revision: number; files: Array<RawFileInfo>}): RawManifest {
        return new RawManifest(
            obj.sessionId,
            obj.revision,
            obj.files
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawManifest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawManifest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawManifest'
    public baboonTypeIdentifier() {
        return RawManifest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return RawManifest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return RawManifest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return RawManifest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RawManifest_JsonCodec {
        return RawManifest_JsonCodec.instance
    }
    public static binCodec(): RawManifest_UEBACodec {
        return RawManifest_UEBACodec.instance
    }
}

export class RawManifest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RawManifest): unknown {
        if (this !== RawManifest_JsonCodec.lazyInstance.value) {
          return RawManifest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "revision": value.revision,
            "files": Array.from(value.files).map(item => RawFileInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RawManifest {
        if (this !== RawManifest_JsonCodec .lazyInstance.value) {
            return RawManifest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RawManifest (
            obj["sessionId"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            (obj["files"] as unknown[]).map(item => RawFileInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawManifest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawManifest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawManifest'
    public baboonTypeIdentifier() {
        return RawManifest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawManifest_JsonCodec())
    public static get instance(): RawManifest_JsonCodec {
        return RawManifest_JsonCodec.lazyInstance.value
    }
}

export class RawManifest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RawManifest, writer: BaboonBinWriter): void {
        if (this !== RawManifest_UEBACodec.lazyInstance.value) {
            RawManifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
            for (const item of value.files) {
                RawFileInfo_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, value.revision);
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                RawFileInfo_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RawManifest {
        if (this !== RawManifest_UEBACodec .lazyInstance.value) {
            return RawManifest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const revision = BinTools.readI32(reader);
        const files = Array.from({ length: BinTools.readCount(reader) }, () => RawFileInfo_UEBACodec.instance.decode(ctx, reader));
        return new RawManifest(
            sessionId,
            revision,
            files,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return RawManifest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return RawManifest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#RawManifest'
    public baboonTypeIdentifier() {
        return RawManifest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RawManifest_UEBACodec())
    public static get instance(): RawManifest_UEBACodec {
        return RawManifest_UEBACodec.lazyInstance.value
    }
}