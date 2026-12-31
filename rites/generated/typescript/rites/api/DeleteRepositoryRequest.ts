import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class DeleteRepositoryRequest implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _expectedRevision: number;

    constructor(id: string, expectedRevision: number) {
        this._id = id
        this._expectedRevision = expectedRevision
    }

    public get id(): string {
        return this._id;
    }
    public get expectedRevision(): number {
        return this._expectedRevision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            expectedRevision: this._expectedRevision
        };
    }

    public with(overrides: {id?: string; expectedRevision?: number}): DeleteRepositoryRequest {
        return new DeleteRepositoryRequest(
            'id' in overrides ? overrides.id! : this._id,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision
        );
    }

    public static fromPlain(obj: {id: string; expectedRevision: number}): DeleteRepositoryRequest {
        return new DeleteRepositoryRequest(
            obj.id,
            obj.expectedRevision
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DeleteRepositoryRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return DeleteRepositoryRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#DeleteRepositoryRequest'
    public baboonTypeIdentifier() {
        return DeleteRepositoryRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return DeleteRepositoryRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return DeleteRepositoryRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return DeleteRepositoryRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): DeleteRepositoryRequest_JsonCodec {
        return DeleteRepositoryRequest_JsonCodec.instance
    }
    public static binCodec(): DeleteRepositoryRequest_UEBACodec {
        return DeleteRepositoryRequest_UEBACodec.instance
    }
}

export class DeleteRepositoryRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DeleteRepositoryRequest): unknown {
        if (this !== DeleteRepositoryRequest_JsonCodec.lazyInstance.value) {
          return DeleteRepositoryRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "expectedRevision": value.expectedRevision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DeleteRepositoryRequest {
        if (this !== DeleteRepositoryRequest_JsonCodec .lazyInstance.value) {
            return DeleteRepositoryRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new DeleteRepositoryRequest (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["expectedRevision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DeleteRepositoryRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return DeleteRepositoryRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#DeleteRepositoryRequest'
    public baboonTypeIdentifier() {
        return DeleteRepositoryRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeleteRepositoryRequest_JsonCodec())
    public static get instance(): DeleteRepositoryRequest_JsonCodec {
        return DeleteRepositoryRequest_JsonCodec.lazyInstance.value
    }
}

export class DeleteRepositoryRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DeleteRepositoryRequest, writer: BaboonBinWriter): void {
        if (this !== DeleteRepositoryRequest_UEBACodec.lazyInstance.value) {
            DeleteRepositoryRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.id);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeI32(writer, value.expectedRevision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DeleteRepositoryRequest {
        if (this !== DeleteRepositoryRequest_UEBACodec .lazyInstance.value) {
            return DeleteRepositoryRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const expectedRevision = BinTools.readI32(reader);
        return new DeleteRepositoryRequest(
            id,
            expectedRevision,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DeleteRepositoryRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return DeleteRepositoryRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#DeleteRepositoryRequest'
    public baboonTypeIdentifier() {
        return DeleteRepositoryRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeleteRepositoryRequest_UEBACodec())
    public static get instance(): DeleteRepositoryRequest_UEBACodec {
        return DeleteRepositoryRequest_UEBACodec.lazyInstance.value
    }
}