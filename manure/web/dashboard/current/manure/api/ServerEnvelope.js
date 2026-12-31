import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { Result_JsonCodec, Result_UEBACodec } from './Result.js';
export class ServerEnvelope {
    _requestId;
    _result;
    constructor(requestId, result) {
        this._requestId = requestId;
        this._result = result;
    }
    get requestId() {
        return this._requestId;
    }
    get result() {
        return this._result;
    }
    toJSON() {
        return {
            requestId: this._requestId,
            result: this._result
        };
    }
    with(overrides) {
        return new ServerEnvelope('requestId' in overrides ? overrides.requestId : this._requestId, 'result' in overrides ? overrides.result : this._result);
    }
    static fromPlain(obj) {
        return new ServerEnvelope(obj.requestId, obj.result);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ServerEnvelope.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ServerEnvelope.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ServerEnvelope';
    baboonTypeIdentifier() {
        return ServerEnvelope.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ServerEnvelope.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ServerEnvelope.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ServerEnvelope.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ServerEnvelope_JsonCodec.instance;
    }
    static binCodec() {
        return ServerEnvelope_UEBACodec.instance;
    }
}
export class ServerEnvelope_JsonCodec {
    encode(ctx, value) {
        if (this !== ServerEnvelope_JsonCodec.lazyInstance.value) {
            return ServerEnvelope_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "requestId": value.requestId,
            "result": Result_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        };
    }
    decode(ctx, json) {
        if (this !== ServerEnvelope_JsonCodec.lazyInstance.value) {
            return ServerEnvelope_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ServerEnvelope(obj["requestId"], Result_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ServerEnvelope_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ServerEnvelope_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ServerEnvelope';
    baboonTypeIdentifier() {
        return ServerEnvelope_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ServerEnvelope_JsonCodec());
    static get instance() {
        return ServerEnvelope_JsonCodec.lazyInstance.value;
    }
}
export class ServerEnvelope_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ServerEnvelope_UEBACodec.lazyInstance.value) {
            ServerEnvelope_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                Result_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeUuid(writer, value.requestId);
            Result_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== ServerEnvelope_UEBACodec.lazyInstance.value) {
            return ServerEnvelope_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const result = Result_UEBACodec.instance.decode(ctx, reader);
        return new ServerEnvelope(requestId, result);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ServerEnvelope_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ServerEnvelope_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ServerEnvelope';
    baboonTypeIdentifier() {
        return ServerEnvelope_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ServerEnvelope_UEBACodec());
    static get instance() {
        return ServerEnvelope_UEBACodec.lazyInstance.value;
    }
}
