import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ContentCommand, ContentCommand_JsonCodec, ContentCommand_UEBACodec} from './ContentCommand.js'

export class ContentEnvelope implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _apiVersion: string;
    private readonly _command: ContentCommand;

    constructor(requestId: string, apiVersion: string, command: ContentCommand) {
        this._requestId = requestId
        this._apiVersion = apiVersion
        this._command = command
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get apiVersion(): string {
        return this._apiVersion;
    }
    public get command(): ContentCommand {
        return this._command;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            apiVersion: this._apiVersion,
            command: this._command
        };
    }

    public with(overrides: {requestId?: string; apiVersion?: string; command?: ContentCommand}): ContentEnvelope {
        return new ContentEnvelope(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'apiVersion' in overrides ? overrides.apiVersion! : this._apiVersion,
            'command' in overrides ? overrides.command! : this._command
        );
    }

    public static fromPlain(obj: {requestId: string; apiVersion: string; command: ContentCommand}): ContentEnvelope {
        return new ContentEnvelope(
            obj.requestId,
            obj.apiVersion,
            obj.command
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ContentEnvelope.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ContentEnvelope.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ContentEnvelope'
    public baboonTypeIdentifier() {
        return ContentEnvelope.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ContentEnvelope.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ContentEnvelope.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ContentEnvelope.BaboonMinReaderVersions
    }
    public static jsonCodec(): ContentEnvelope_JsonCodec {
        return ContentEnvelope_JsonCodec.instance
    }
    public static binCodec(): ContentEnvelope_UEBACodec {
        return ContentEnvelope_UEBACodec.instance
    }
}

export class ContentEnvelope_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ContentEnvelope): unknown {
        if (this !== ContentEnvelope_JsonCodec.lazyInstance.value) {
          return ContentEnvelope_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "apiVersion": value.apiVersion,
            "command": ContentCommand_JsonCodec.instance.encode(BaboonCodecContext.Default, value.command),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ContentEnvelope {
        if (this !== ContentEnvelope_JsonCodec .lazyInstance.value) {
            return ContentEnvelope_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ContentEnvelope (
            obj["requestId"] as string,
            obj["apiVersion"] as string,
            ContentCommand_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["command"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ContentEnvelope_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ContentEnvelope_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ContentEnvelope'
    public baboonTypeIdentifier() {
        return ContentEnvelope_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContentEnvelope_JsonCodec())
    public static get instance(): ContentEnvelope_JsonCodec {
        return ContentEnvelope_JsonCodec.lazyInstance.value
    }
}

export class ContentEnvelope_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ContentEnvelope, writer: BaboonBinWriter): void {
        if (this !== ContentEnvelope_UEBACodec.lazyInstance.value) {
            ContentEnvelope_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.apiVersion);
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
                ContentCommand_UEBACodec.instance.encode(ctx, value.command, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.apiVersion);
            ContentCommand_UEBACodec.instance.encode(ctx, value.command, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ContentEnvelope {
        if (this !== ContentEnvelope_UEBACodec .lazyInstance.value) {
            return ContentEnvelope_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const apiVersion = BinTools.readString(reader);
        const command = ContentCommand_UEBACodec.instance.decode(ctx, reader);
        return new ContentEnvelope(
            requestId,
            apiVersion,
            command,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ContentEnvelope_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ContentEnvelope_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ContentEnvelope'
    public baboonTypeIdentifier() {
        return ContentEnvelope_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ContentEnvelope_UEBACodec())
    public static get instance(): ContentEnvelope_UEBACodec {
        return ContentEnvelope_UEBACodec.lazyInstance.value
    }
}