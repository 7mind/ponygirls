import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { Command_JsonCodec, Command_UEBACodec } from './Command.js';
export class ClientEnvelope {
    _requestId;
    _apiVersion;
    _command;
    constructor(requestId, apiVersion, command) {
        this._requestId = requestId;
        this._apiVersion = apiVersion;
        this._command = command;
    }
    get requestId() {
        return this._requestId;
    }
    get apiVersion() {
        return this._apiVersion;
    }
    get command() {
        return this._command;
    }
    toJSON() {
        return {
            requestId: this._requestId,
            apiVersion: this._apiVersion,
            command: this._command
        };
    }
    with(overrides) {
        return new ClientEnvelope('requestId' in overrides ? overrides.requestId : this._requestId, 'apiVersion' in overrides ? overrides.apiVersion : this._apiVersion, 'command' in overrides ? overrides.command : this._command);
    }
    static fromPlain(obj) {
        return new ClientEnvelope(obj.requestId, obj.apiVersion, obj.command);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ClientEnvelope.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ClientEnvelope.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ClientEnvelope';
    baboonTypeIdentifier() {
        return ClientEnvelope.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ClientEnvelope.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ClientEnvelope.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ClientEnvelope.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ClientEnvelope_JsonCodec.instance;
    }
    static binCodec() {
        return ClientEnvelope_UEBACodec.instance;
    }
}
export class ClientEnvelope_JsonCodec {
    encode(ctx, value) {
        if (this !== ClientEnvelope_JsonCodec.lazyInstance.value) {
            return ClientEnvelope_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "requestId": value.requestId,
            "apiVersion": value.apiVersion,
            "command": Command_JsonCodec.instance.encode(BaboonCodecContext.Default, value.command),
        };
    }
    decode(ctx, json) {
        if (this !== ClientEnvelope_JsonCodec.lazyInstance.value) {
            return ClientEnvelope_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ClientEnvelope(obj["requestId"], obj["apiVersion"], Command_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["command"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ClientEnvelope_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ClientEnvelope_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ClientEnvelope';
    baboonTypeIdentifier() {
        return ClientEnvelope_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ClientEnvelope_JsonCodec());
    static get instance() {
        return ClientEnvelope_JsonCodec.lazyInstance.value;
    }
}
export class ClientEnvelope_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ClientEnvelope_UEBACodec.lazyInstance.value) {
            ClientEnvelope_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeString(buffer, value.apiVersion);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                Command_UEBACodec.instance.encode(ctx, value.command, buffer);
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
            BinTools.writeString(writer, value.apiVersion);
            Command_UEBACodec.instance.encode(ctx, value.command, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== ClientEnvelope_UEBACodec.lazyInstance.value) {
            return ClientEnvelope_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const apiVersion = BinTools.readString(reader);
        const command = Command_UEBACodec.instance.decode(ctx, reader);
        return new ClientEnvelope(requestId, apiVersion, command);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ClientEnvelope_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ClientEnvelope_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ClientEnvelope';
    baboonTypeIdentifier() {
        return ClientEnvelope_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ClientEnvelope_UEBACodec());
    static get instance() {
        return ClientEnvelope_UEBACodec.lazyInstance.value;
    }
}
