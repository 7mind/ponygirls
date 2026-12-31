import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ManualRunRequest implements BaboonGeneratedLatest {
    private readonly _repositoryId: string;
    private readonly _riteId: string;
    private readonly _requestId: string;

    constructor(repositoryId: string, riteId: string, requestId: string) {
        this._repositoryId = repositoryId
        this._riteId = riteId
        this._requestId = requestId
    }

    public get repositoryId(): string {
        return this._repositoryId;
    }
    public get riteId(): string {
        return this._riteId;
    }
    public get requestId(): string {
        return this._requestId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            repositoryId: this._repositoryId,
            riteId: this._riteId,
            requestId: this._requestId
        };
    }

    public with(overrides: {repositoryId?: string; riteId?: string; requestId?: string}): ManualRunRequest {
        return new ManualRunRequest(
            'repositoryId' in overrides ? overrides.repositoryId! : this._repositoryId,
            'riteId' in overrides ? overrides.riteId! : this._riteId,
            'requestId' in overrides ? overrides.requestId! : this._requestId
        );
    }

    public static fromPlain(obj: {repositoryId: string; riteId: string; requestId: string}): ManualRunRequest {
        return new ManualRunRequest(
            obj.repositoryId,
            obj.riteId,
            obj.requestId
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ManualRunRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return ManualRunRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#ManualRunRequest'
    public baboonTypeIdentifier() {
        return ManualRunRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return ManualRunRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return ManualRunRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return ManualRunRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ManualRunRequest_JsonCodec {
        return ManualRunRequest_JsonCodec.instance
    }
    public static binCodec(): ManualRunRequest_UEBACodec {
        return ManualRunRequest_UEBACodec.instance
    }
}

export class ManualRunRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManualRunRequest): unknown {
        if (this !== ManualRunRequest_JsonCodec.lazyInstance.value) {
          return ManualRunRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "repositoryId": value.repositoryId,
            "riteId": value.riteId,
            "requestId": value.requestId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManualRunRequest {
        if (this !== ManualRunRequest_JsonCodec .lazyInstance.value) {
            return ManualRunRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManualRunRequest (
            obj["repositoryId"] as string,
            obj["riteId"] as string,
            obj["requestId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ManualRunRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return ManualRunRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#ManualRunRequest'
    public baboonTypeIdentifier() {
        return ManualRunRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManualRunRequest_JsonCodec())
    public static get instance(): ManualRunRequest_JsonCodec {
        return ManualRunRequest_JsonCodec.lazyInstance.value
    }
}

export class ManualRunRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManualRunRequest, writer: BaboonBinWriter): void {
        if (this !== ManualRunRequest_UEBACodec.lazyInstance.value) {
            ManualRunRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.repositoryId);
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
                BinTools.writeString(buffer, value.riteId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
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
            BinTools.writeString(writer, value.repositoryId);
            BinTools.writeString(writer, value.riteId);
            BinTools.writeUuid(writer, value.requestId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManualRunRequest {
        if (this !== ManualRunRequest_UEBACodec .lazyInstance.value) {
            return ManualRunRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const repositoryId = BinTools.readString(reader);
        const riteId = BinTools.readString(reader);
        const requestId = BinTools.readUuid(reader);
        return new ManualRunRequest(
            repositoryId,
            riteId,
            requestId,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ManualRunRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return ManualRunRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#ManualRunRequest'
    public baboonTypeIdentifier() {
        return ManualRunRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManualRunRequest_UEBACodec())
    public static get instance(): ManualRunRequest_UEBACodec {
        return ManualRunRequest_UEBACodec.lazyInstance.value
    }
}