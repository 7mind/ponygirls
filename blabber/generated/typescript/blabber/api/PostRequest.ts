import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class PostRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _sessionKey: string;
    private readonly _to: Array<string>;
    private readonly _body: string;
    private readonly _replyTo: number | undefined;
    private readonly _requestId: string;

    constructor(room: string, sessionKey: string, to: Array<string>, body: string, replyTo: number | undefined, requestId: string) {
        this._room = room
        this._sessionKey = sessionKey
        this._to = to
        this._body = body
        this._replyTo = replyTo
        this._requestId = requestId
    }

    public get room(): string {
        return this._room;
    }
    public get sessionKey(): string {
        return this._sessionKey;
    }
    public get to(): Array<string> {
        return this._to;
    }
    public get body(): string {
        return this._body;
    }
    public get replyTo(): number | undefined {
        return this._replyTo;
    }
    public get requestId(): string {
        return this._requestId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            sessionKey: this._sessionKey,
            to: this._to,
            body: this._body,
            replyTo: this._replyTo !== undefined ? this._replyTo : undefined,
            requestId: this._requestId
        };
    }

    public with(overrides: {room?: string; sessionKey?: string; to?: Array<string>; body?: string; replyTo?: number | undefined; requestId?: string}): PostRequest {
        return new PostRequest(
            'room' in overrides ? overrides.room! : this._room,
            'sessionKey' in overrides ? overrides.sessionKey! : this._sessionKey,
            'to' in overrides ? overrides.to! : this._to,
            'body' in overrides ? overrides.body! : this._body,
            'replyTo' in overrides ? overrides.replyTo! : this._replyTo,
            'requestId' in overrides ? overrides.requestId! : this._requestId
        );
    }

    public static fromPlain(obj: {room: string; sessionKey: string; to: Array<string>; body: string; replyTo: number | undefined; requestId: string}): PostRequest {
        return new PostRequest(
            obj.room,
            obj.sessionKey,
            obj.to,
            obj.body,
            obj.replyTo,
            obj.requestId
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PostRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PostRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PostRequest'
    public baboonTypeIdentifier() {
        return PostRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return PostRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return PostRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return PostRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): PostRequest_JsonCodec {
        return PostRequest_JsonCodec.instance
    }
    public static binCodec(): PostRequest_UEBACodec {
        return PostRequest_UEBACodec.instance
    }
}

export class PostRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PostRequest): unknown {
        if (this !== PostRequest_JsonCodec.lazyInstance.value) {
          return PostRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "sessionKey": value.sessionKey,
            "to": Array.from(value.to),
            "body": value.body,
            "replyTo": value.replyTo === undefined ? null : value.replyTo,
            "requestId": value.requestId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PostRequest {
        if (this !== PostRequest_JsonCodec .lazyInstance.value) {
            return PostRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PostRequest (
            obj["room"] as string,
            obj["sessionKey"] as string,
            (obj["to"] as unknown[]).map(item => item as string),
            obj["body"] as string,
            obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : BaboonJsonDecode.i32(obj["replyTo"]),
            obj["requestId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PostRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PostRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PostRequest'
    public baboonTypeIdentifier() {
        return PostRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PostRequest_JsonCodec())
    public static get instance(): PostRequest_JsonCodec {
        return PostRequest_JsonCodec.lazyInstance.value
    }
}

export class PostRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PostRequest, writer: BaboonBinWriter): void {
        if (this !== PostRequest_UEBACodec.lazyInstance.value) {
            PostRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.sessionKey);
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
                BinTools.writeI32(buffer, Array.from(value.to).length);
            for (const item of value.to) {
                BinTools.writeString(buffer, item);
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
                BinTools.writeString(buffer, value.body);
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
                if (value.replyTo === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.replyTo);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.requestId);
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
            BinTools.writeString(writer, value.sessionKey);
            BinTools.writeI32(writer, Array.from(value.to).length);
            for (const item of value.to) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeString(writer, value.body);
            if (value.replyTo === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.replyTo);
            }
            BinTools.writeString(writer, value.requestId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PostRequest {
        if (this !== PostRequest_UEBACodec .lazyInstance.value) {
            return PostRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const sessionKey = BinTools.readString(reader);
        const to = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const body = BinTools.readString(reader);
        const replyTo = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const requestId = BinTools.readString(reader);
        return new PostRequest(
            room,
            sessionKey,
            to,
            body,
            replyTo,
            requestId,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PostRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PostRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PostRequest'
    public baboonTypeIdentifier() {
        return PostRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PostRequest_UEBACodec())
    public static get instance(): PostRequest_UEBACodec {
        return PostRequest_UEBACodec.lazyInstance.value
    }
}