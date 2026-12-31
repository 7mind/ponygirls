import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {NetworkRequest, NetworkRequest_JsonCodec, NetworkRequest_UEBACodec} from './NetworkRequest.js'

export class GatewayRequest implements BaboonGeneratedLatest {
    private readonly _owner: string;
    private readonly _operation: NetworkRequest;

    constructor(owner: string, operation: NetworkRequest) {
        this._owner = owner
        this._operation = operation
    }

    public get owner(): string {
        return this._owner;
    }
    public get operation(): NetworkRequest {
        return this._operation;
    }

    public toJSON(): Record<string, unknown> {
        return {
            owner: this._owner,
            operation: this._operation
        };
    }

    public with(overrides: {owner?: string; operation?: NetworkRequest}): GatewayRequest {
        return new GatewayRequest(
            'owner' in overrides ? overrides.owner! : this._owner,
            'operation' in overrides ? overrides.operation! : this._operation
        );
    }

    public static fromPlain(obj: {owner: string; operation: NetworkRequest}): GatewayRequest {
        return new GatewayRequest(
            obj.owner,
            obj.operation
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#GatewayRequest'
    public baboonTypeIdentifier() {
        return GatewayRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GatewayRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GatewayRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GatewayRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): GatewayRequest_JsonCodec {
        return GatewayRequest_JsonCodec.instance
    }
    public static binCodec(): GatewayRequest_UEBACodec {
        return GatewayRequest_UEBACodec.instance
    }
}

export class GatewayRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GatewayRequest): unknown {
        if (this !== GatewayRequest_JsonCodec.lazyInstance.value) {
          return GatewayRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "owner": value.owner,
            "operation": NetworkRequest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.operation),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GatewayRequest {
        if (this !== GatewayRequest_JsonCodec .lazyInstance.value) {
            return GatewayRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GatewayRequest (
            obj["owner"] as string,
            NetworkRequest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["operation"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#GatewayRequest'
    public baboonTypeIdentifier() {
        return GatewayRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayRequest_JsonCodec())
    public static get instance(): GatewayRequest_JsonCodec {
        return GatewayRequest_JsonCodec.lazyInstance.value
    }
}

export class GatewayRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GatewayRequest, writer: BaboonBinWriter): void {
        if (this !== GatewayRequest_UEBACodec.lazyInstance.value) {
            GatewayRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.owner);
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
                NetworkRequest_UEBACodec.instance.encode(ctx, value.operation, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.owner);
            NetworkRequest_UEBACodec.instance.encode(ctx, value.operation, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GatewayRequest {
        if (this !== GatewayRequest_UEBACodec .lazyInstance.value) {
            return GatewayRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const owner = BinTools.readString(reader);
        const operation = NetworkRequest_UEBACodec.instance.decode(ctx, reader);
        return new GatewayRequest(
            owner,
            operation,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GatewayRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return GatewayRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#GatewayRequest'
    public baboonTypeIdentifier() {
        return GatewayRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GatewayRequest_UEBACodec())
    public static get instance(): GatewayRequest_UEBACodec {
        return GatewayRequest_UEBACodec.lazyInstance.value
    }
}