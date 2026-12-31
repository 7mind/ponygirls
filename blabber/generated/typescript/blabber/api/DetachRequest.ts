import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class DetachRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _sessionKey: string | undefined;
    private readonly _handle: string | undefined;

    constructor(room: string, sessionKey: string | undefined, handle: string | undefined) {
        this._room = room
        this._sessionKey = sessionKey
        this._handle = handle
    }

    public get room(): string {
        return this._room;
    }
    public get sessionKey(): string | undefined {
        return this._sessionKey;
    }
    public get handle(): string | undefined {
        return this._handle;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            sessionKey: this._sessionKey !== undefined ? this._sessionKey : undefined,
            handle: this._handle !== undefined ? this._handle : undefined
        };
    }

    public with(overrides: {room?: string; sessionKey?: string | undefined; handle?: string | undefined}): DetachRequest {
        return new DetachRequest(
            'room' in overrides ? overrides.room! : this._room,
            'sessionKey' in overrides ? overrides.sessionKey! : this._sessionKey,
            'handle' in overrides ? overrides.handle! : this._handle
        );
    }

    public static fromPlain(obj: {room: string; sessionKey: string | undefined; handle: string | undefined}): DetachRequest {
        return new DetachRequest(
            obj.room,
            obj.sessionKey,
            obj.handle
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DetachRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return DetachRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#DetachRequest'
    public baboonTypeIdentifier() {
        return DetachRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return DetachRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return DetachRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return DetachRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): DetachRequest_JsonCodec {
        return DetachRequest_JsonCodec.instance
    }
    public static binCodec(): DetachRequest_UEBACodec {
        return DetachRequest_UEBACodec.instance
    }
}

export class DetachRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DetachRequest): unknown {
        if (this !== DetachRequest_JsonCodec.lazyInstance.value) {
          return DetachRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "sessionKey": value.sessionKey === undefined ? null : value.sessionKey,
            "handle": value.handle === undefined ? null : value.handle,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DetachRequest {
        if (this !== DetachRequest_JsonCodec .lazyInstance.value) {
            return DetachRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new DetachRequest (
            obj["room"] as string,
            obj["sessionKey"] === undefined || obj["sessionKey"] === null ? undefined : obj["sessionKey"] === undefined || obj["sessionKey"] === null ? undefined : obj["sessionKey"] as string,
            obj["handle"] === undefined || obj["handle"] === null ? undefined : obj["handle"] === undefined || obj["handle"] === null ? undefined : obj["handle"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DetachRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return DetachRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#DetachRequest'
    public baboonTypeIdentifier() {
        return DetachRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DetachRequest_JsonCodec())
    public static get instance(): DetachRequest_JsonCodec {
        return DetachRequest_JsonCodec.lazyInstance.value
    }
}

export class DetachRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DetachRequest, writer: BaboonBinWriter): void {
        if (this !== DetachRequest_UEBACodec.lazyInstance.value) {
            DetachRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.room);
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
                if (value.sessionKey === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.sessionKey);
            }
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
                if (value.handle === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.handle);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.room);
            if (value.sessionKey === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.sessionKey);
            }
            if (value.handle === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.handle);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DetachRequest {
        if (this !== DetachRequest_UEBACodec .lazyInstance.value) {
            return DetachRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const sessionKey = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const handle = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new DetachRequest(
            room,
            sessionKey,
            handle,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return DetachRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return DetachRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#DetachRequest'
    public baboonTypeIdentifier() {
        return DetachRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DetachRequest_UEBACodec())
    public static get instance(): DetachRequest_UEBACodec {
        return DetachRequest_UEBACodec.lazyInstance.value
    }
}