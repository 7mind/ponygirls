import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ContentCommand_JsonCodec, ContentCommand_UEBACodec } from './ContentCommand.js';
export class ContentEnvelope {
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
        return new ContentEnvelope('requestId' in overrides ? overrides.requestId : this._requestId, 'apiVersion' in overrides ? overrides.apiVersion : this._apiVersion, 'command' in overrides ? overrides.command : this._command);
    }
    static fromPlain(obj) {
        return new ContentEnvelope(obj.requestId, obj.apiVersion, obj.command);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ContentEnvelope.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ContentEnvelope.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ContentEnvelope';
    baboonTypeIdentifier() {
        return ContentEnvelope.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ContentEnvelope.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ContentEnvelope.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ContentEnvelope.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ContentEnvelope_JsonCodec.instance;
    }
    static binCodec() {
        return ContentEnvelope_UEBACodec.instance;
    }
}
export class ContentEnvelope_JsonCodec {
    encode(ctx, value) {
        if (this !== ContentEnvelope_JsonCodec.lazyInstance.value) {
            return ContentEnvelope_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "requestId": value.requestId,
            "apiVersion": value.apiVersion,
            "command": ContentCommand_JsonCodec.instance.encode(BaboonCodecContext.Default, value.command),
        };
    }
    decode(ctx, json) {
        if (this !== ContentEnvelope_JsonCodec.lazyInstance.value) {
            return ContentEnvelope_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ContentEnvelope(obj["requestId"], obj["apiVersion"], ContentCommand_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["command"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ContentEnvelope_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ContentEnvelope_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ContentEnvelope';
    baboonTypeIdentifier() {
        return ContentEnvelope_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ContentEnvelope_JsonCodec());
    static get instance() {
        return ContentEnvelope_JsonCodec.lazyInstance.value;
    }
}
export class ContentEnvelope_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ContentEnvelope_UEBACodec.lazyInstance.value) {
            ContentEnvelope_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                ContentCommand_UEBACodec.instance.encode(ctx, value.command, buffer);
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
            ContentCommand_UEBACodec.instance.encode(ctx, value.command, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== ContentEnvelope_UEBACodec.lazyInstance.value) {
            return ContentEnvelope_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const apiVersion = BinTools.readString(reader);
        const command = ContentCommand_UEBACodec.instance.decode(ctx, reader);
        return new ContentEnvelope(requestId, apiVersion, command);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ContentEnvelope_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ContentEnvelope_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ContentEnvelope';
    baboonTypeIdentifier() {
        return ContentEnvelope_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ContentEnvelope_UEBACodec());
    static get instance() {
        return ContentEnvelope_UEBACodec.lazyInstance.value;
    }
}
