import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Result, Result_JsonCodec, Result_UEBACodec} from './Result.js'

export class ServerEnvelope implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _result: Result;

    constructor(requestId: string, result: Result) {
        this._requestId = requestId
        this._result = result
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get result(): Result {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            result: this._result
        };
    }

    public with(overrides: {requestId?: string; result?: Result}): ServerEnvelope {
        return new ServerEnvelope(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {requestId: string; result: Result}): ServerEnvelope {
        return new ServerEnvelope(
            obj.requestId,
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ServerEnvelope.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ServerEnvelope.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ServerEnvelope'
    public baboonTypeIdentifier() {
        return ServerEnvelope.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ServerEnvelope.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ServerEnvelope.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ServerEnvelope.BaboonMinReaderVersions
    }
    public static jsonCodec(): ServerEnvelope_JsonCodec {
        return ServerEnvelope_JsonCodec.instance
    }
    public static binCodec(): ServerEnvelope_UEBACodec {
        return ServerEnvelope_UEBACodec.instance
    }
}

export class ServerEnvelope_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ServerEnvelope): unknown {
        if (this !== ServerEnvelope_JsonCodec.lazyInstance.value) {
          return ServerEnvelope_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "result": Result_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ServerEnvelope {
        if (this !== ServerEnvelope_JsonCodec .lazyInstance.value) {
            return ServerEnvelope_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ServerEnvelope (
            obj["requestId"] as string,
            Result_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ServerEnvelope_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ServerEnvelope_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ServerEnvelope'
    public baboonTypeIdentifier() {
        return ServerEnvelope_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerEnvelope_JsonCodec())
    public static get instance(): ServerEnvelope_JsonCodec {
        return ServerEnvelope_JsonCodec.lazyInstance.value
    }
}

export class ServerEnvelope_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ServerEnvelope, writer: BaboonBinWriter): void {
        if (this !== ServerEnvelope_UEBACodec.lazyInstance.value) {
            ServerEnvelope_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Result_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            Result_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ServerEnvelope {
        if (this !== ServerEnvelope_UEBACodec .lazyInstance.value) {
            return ServerEnvelope_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const result = Result_UEBACodec.instance.decode(ctx, reader);
        return new ServerEnvelope(
            requestId,
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ServerEnvelope_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ServerEnvelope_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ServerEnvelope'
    public baboonTypeIdentifier() {
        return ServerEnvelope_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerEnvelope_UEBACodec())
    public static get instance(): ServerEnvelope_UEBACodec {
        return ServerEnvelope_UEBACodec.lazyInstance.value
    }
}