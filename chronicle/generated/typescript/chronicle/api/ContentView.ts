import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ContentView implements BaboonGeneratedLatest {
    private readonly _revision: number;
    private readonly _generationId: string | undefined;

    constructor(revision: number, generationId: string | undefined) {
        this._revision = revision
        this._generationId = generationId
    }

    public get revision(): number {
        return this._revision;
    }
    public get generationId(): string | undefined {
        return this._generationId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            revision: this._revision,
            generationId: this._generationId !== undefined ? this._generationId : undefined
        };
    }

    public with(overrides: {revision?: number; generationId?: string | undefined}): ContentView {
        return new ContentView(
            'revision' in overrides ? overrides.revision! : this._revision,
            'generationId' in overrides ? overrides.generationId! : this._generationId
        );
    }

    public static fromPlain(obj: {revision: number; generationId: string | undefined}): ContentView {
        return new ContentView(
            obj.revision,
            obj.generationId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ContentView.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ContentView.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ContentView'
    public baboonTypeIdentifier() {
        return ContentView.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ContentView.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ContentView.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ContentView.BaboonMinReaderVersions
    }
    public static jsonCodec(): ContentView_JsonCodec {
        return ContentView_JsonCodec.instance
    }
    public static binCodec(): ContentView_UEBACodec {
        return ContentView_UEBACodec.instance
    }
}

export class ContentView_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ContentView): unknown {
        if (this !== ContentView_JsonCodec.lazyInstance.value) {
          return ContentView_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "revision": value.revision,
            "generationId": value.generationId === undefined ? null : value.generationId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ContentView {
        if (this !== ContentView_JsonCodec .lazyInstance.value) {
            return ContentView_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ContentView (
            BaboonJsonDecode.i32(obj["revision"]),
            obj["generationId"] === undefined || obj["generationId"] === null ? undefined : obj["generationId"] === undefined || obj["generationId"] === null ? undefined : obj["generationId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ContentView_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ContentView_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ContentView'
    public baboonTypeIdentifier() {
        return ContentView_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContentView_JsonCodec())
    public static get instance(): ContentView_JsonCodec {
        return ContentView_JsonCodec.lazyInstance.value
    }
}

export class ContentView_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ContentView, writer: BaboonBinWriter): void {
        if (this !== ContentView_UEBACodec.lazyInstance.value) {
            ContentView_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                if (value.generationId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeUuid(buffer, value.generationId);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([17, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.revision);
            if (value.generationId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeUuid(writer, value.generationId);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ContentView {
        if (this !== ContentView_UEBACodec .lazyInstance.value) {
            return ContentView_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const revision = BinTools.readI32(reader);
        const generationId = (!BinTools.readBool(reader) ? undefined : BinTools.readUuid(reader));
        return new ContentView(
            revision,
            generationId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ContentView_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ContentView_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ContentView'
    public baboonTypeIdentifier() {
        return ContentView_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContentView_UEBACodec())
    public static get instance(): ContentView_UEBACodec {
        return ContentView_UEBACodec.lazyInstance.value
    }
}