import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RequestTransport, RequestTransport_JsonCodec, RequestTransport_UEBACodec} from './RequestTransport.js'

export class RequestTrace implements BaboonGeneratedLatest {
    private readonly _hostRequestId: string;
    private readonly _operation: string;
    private readonly _transport: RequestTransport;

    constructor(hostRequestId: string, operation: string, transport: RequestTransport) {
        this._hostRequestId = hostRequestId
        this._operation = operation
        this._transport = transport
    }

    public get hostRequestId(): string {
        return this._hostRequestId;
    }
    public get operation(): string {
        return this._operation;
    }
    public get transport(): RequestTransport {
        return this._transport;
    }

    public toJSON(): Record<string, unknown> {
        return {
            hostRequestId: this._hostRequestId,
            operation: this._operation,
            transport: this._transport
        };
    }

    public with(overrides: {hostRequestId?: string; operation?: string; transport?: RequestTransport}): RequestTrace {
        return new RequestTrace(
            'hostRequestId' in overrides ? overrides.hostRequestId! : this._hostRequestId,
            'operation' in overrides ? overrides.operation! : this._operation,
            'transport' in overrides ? overrides.transport! : this._transport
        );
    }

    public static fromPlain(obj: {hostRequestId: string; operation: string; transport: RequestTransport}): RequestTrace {
        return new RequestTrace(
            obj.hostRequestId,
            obj.operation,
            obj.transport
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RequestTrace.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RequestTrace.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RequestTrace'
    public baboonTypeIdentifier() {
        return RequestTrace.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return RequestTrace.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return RequestTrace.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return RequestTrace.BaboonMinReaderVersions
    }
    public static jsonCodec(): RequestTrace_JsonCodec {
        return RequestTrace_JsonCodec.instance
    }
    public static binCodec(): RequestTrace_UEBACodec {
        return RequestTrace_UEBACodec.instance
    }
}

export class RequestTrace_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RequestTrace): unknown {
        if (this !== RequestTrace_JsonCodec.lazyInstance.value) {
          return RequestTrace_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "hostRequestId": value.hostRequestId,
            "operation": value.operation,
            "transport": RequestTransport_JsonCodec.instance.encode(BaboonCodecContext.Default, value.transport),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RequestTrace {
        if (this !== RequestTrace_JsonCodec .lazyInstance.value) {
            return RequestTrace_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RequestTrace (
            obj["hostRequestId"] as string,
            obj["operation"] as string,
            RequestTransport_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["transport"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RequestTrace_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RequestTrace_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RequestTrace'
    public baboonTypeIdentifier() {
        return RequestTrace_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RequestTrace_JsonCodec())
    public static get instance(): RequestTrace_JsonCodec {
        return RequestTrace_JsonCodec.lazyInstance.value
    }
}

export class RequestTrace_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RequestTrace, writer: BaboonBinWriter): void {
        if (this !== RequestTrace_UEBACodec.lazyInstance.value) {
            RequestTrace_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.hostRequestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.operation);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                RequestTransport_UEBACodec.instance.encode(ctx, value.transport, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.hostRequestId);
            BinTools.writeString(writer, value.operation);
            RequestTransport_UEBACodec.instance.encode(ctx, value.transport, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RequestTrace {
        if (this !== RequestTrace_UEBACodec .lazyInstance.value) {
            return RequestTrace_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const hostRequestId = BinTools.readUuid(reader);
        const operation = BinTools.readString(reader);
        const transport = RequestTransport_UEBACodec.instance.decode(ctx, reader);
        return new RequestTrace(
            hostRequestId,
            operation,
            transport,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RequestTrace_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RequestTrace_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RequestTrace'
    public baboonTypeIdentifier() {
        return RequestTrace_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RequestTrace_UEBACodec())
    public static get instance(): RequestTrace_UEBACodec {
        return RequestTrace_UEBACodec.lazyInstance.value
    }
}