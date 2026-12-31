import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class DeleteCredentialRequest implements BaboonGeneratedLatest {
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

    public with(overrides: {id?: string; expectedRevision?: number}): DeleteCredentialRequest {
        return new DeleteCredentialRequest(
            'id' in overrides ? overrides.id! : this._id,
            'expectedRevision' in overrides ? overrides.expectedRevision! : this._expectedRevision
        );
    }

    public static fromPlain(obj: {id: string; expectedRevision: number}): DeleteCredentialRequest {
        return new DeleteCredentialRequest(
            obj.id,
            obj.expectedRevision
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DeleteCredentialRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return DeleteCredentialRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#DeleteCredentialRequest'
    public baboonTypeIdentifier() {
        return DeleteCredentialRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return DeleteCredentialRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return DeleteCredentialRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return DeleteCredentialRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): DeleteCredentialRequest_JsonCodec {
        return DeleteCredentialRequest_JsonCodec.instance
    }
    public static binCodec(): DeleteCredentialRequest_UEBACodec {
        return DeleteCredentialRequest_UEBACodec.instance
    }
}

export class DeleteCredentialRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DeleteCredentialRequest): unknown {
        if (this !== DeleteCredentialRequest_JsonCodec.lazyInstance.value) {
          return DeleteCredentialRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "expectedRevision": value.expectedRevision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DeleteCredentialRequest {
        if (this !== DeleteCredentialRequest_JsonCodec .lazyInstance.value) {
            return DeleteCredentialRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new DeleteCredentialRequest (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["expectedRevision"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DeleteCredentialRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return DeleteCredentialRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#DeleteCredentialRequest'
    public baboonTypeIdentifier() {
        return DeleteCredentialRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeleteCredentialRequest_JsonCodec())
    public static get instance(): DeleteCredentialRequest_JsonCodec {
        return DeleteCredentialRequest_JsonCodec.lazyInstance.value
    }
}

export class DeleteCredentialRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DeleteCredentialRequest, writer: BaboonBinWriter): void {
        if (this !== DeleteCredentialRequest_UEBACodec.lazyInstance.value) {
            DeleteCredentialRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            BinTools.writeUuid(writer, value.id);
            BinTools.writeI32(writer, value.expectedRevision);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DeleteCredentialRequest {
        if (this !== DeleteCredentialRequest_UEBACodec .lazyInstance.value) {
            return DeleteCredentialRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const expectedRevision = BinTools.readI32(reader);
        return new DeleteCredentialRequest(
            id,
            expectedRevision,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DeleteCredentialRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return DeleteCredentialRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#DeleteCredentialRequest'
    public baboonTypeIdentifier() {
        return DeleteCredentialRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeleteCredentialRequest_UEBACodec())
    public static get instance(): DeleteCredentialRequest_UEBACodec {
        return DeleteCredentialRequest_UEBACodec.lazyInstance.value
    }
}