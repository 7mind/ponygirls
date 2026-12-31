import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {DocumentPayload, DocumentPayload_JsonCodec, DocumentPayload_UEBACodec} from './DocumentPayload.js'

export class PutRequest implements BaboonGeneratedLatest {
    private readonly _key: string;
    private readonly _document: DocumentPayload;
    private readonly _expectedRevision: number;
    private readonly _requestId: string;

    constructor(key: string, document: DocumentPayload, expectedRevision: number, requestId: string) {
        this._key = key
        this._document = document
        this._expectedRevision = expectedRevision
        this._requestId = requestId
    }

    public get key(): string {
        return this._key;
    }
    public get document(): DocumentPayload {
        return this._document;
    }
    public get expectedRevision(): number {
        return this._expectedRevision;
    }
    public get requestId(): string {
        return this._requestId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            key: this._key,
            document: this._document,
            expectedRevision: this._expectedRevision,
            requestId: this._requestId
        };
    }

    public with(overrides: {key?: string; document?: DocumentPayload; expectedRevision?: number; requestId?: string}): PutRequest {
        return new PutRequest(
            'key' in overrides ? overrides.key! : this._key,
            'document' in overrides ? overrides.document! : this._document,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision,
            'requestId' in overrides ? overrides.requestId! : this._requestId
        );
    }

    public static fromPlain(obj: {key: string; document: DocumentPayload; expectedRevision: number; requestId: string}): PutRequest {
        return new PutRequest(
            obj.key,
            obj.document,
            obj.expectedRevision,
            obj.requestId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PutRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return PutRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#PutRequest'
    public baboonTypeIdentifier() {
        return PutRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return PutRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return PutRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return PutRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): PutRequest_JsonCodec {
        return PutRequest_JsonCodec.instance
    }
    public static binCodec(): PutRequest_UEBACodec {
        return PutRequest_UEBACodec.instance
    }
}

export class PutRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PutRequest): unknown {
        if (this !== PutRequest_JsonCodec.lazyInstance.value) {
          return PutRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "key": value.key,
            "document": DocumentPayload_JsonCodec.instance.encode(BaboonCodecContext.Default, value.document),
            "expectedRevision": value.expectedRevision,
            "requestId": value.requestId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PutRequest {
        if (this !== PutRequest_JsonCodec .lazyInstance.value) {
            return PutRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PutRequest (
            obj["key"] as string,
            DocumentPayload_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["document"]),
            BaboonJsonDecode.i32(obj["expectedRevision"]),
            obj["requestId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PutRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return PutRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#PutRequest'
    public baboonTypeIdentifier() {
        return PutRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PutRequest_JsonCodec())
    public static get instance(): PutRequest_JsonCodec {
        return PutRequest_JsonCodec.lazyInstance.value
    }
}

export class PutRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PutRequest, writer: BaboonBinWriter): void {
        if (this !== PutRequest_UEBACodec.lazyInstance.value) {
            PutRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.key);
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
                DocumentPayload_UEBACodec.instance.encode(ctx, value.document, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.expectedRevision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.key);
            DocumentPayload_UEBACodec.instance.encode(ctx, value.document, writer);
            BinTools.writeI32(writer, value.expectedRevision);
            BinTools.writeUuid(writer, value.requestId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PutRequest {
        if (this !== PutRequest_UEBACodec .lazyInstance.value) {
            return PutRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const key = BinTools.readString(reader);
        const document = DocumentPayload_UEBACodec.instance.decode(ctx, reader);
        const expectedRevision = BinTools.readI32(reader);
        const requestId = BinTools.readUuid(reader);
        return new PutRequest(
            key,
            document,
            expectedRevision,
            requestId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return PutRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return PutRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#PutRequest'
    public baboonTypeIdentifier() {
        return PutRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PutRequest_UEBACodec())
    public static get instance(): PutRequest_UEBACodec {
        return PutRequest_UEBACodec.lazyInstance.value
    }
}