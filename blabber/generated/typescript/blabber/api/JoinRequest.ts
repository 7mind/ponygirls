import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class JoinRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _about: string;
    private readonly _topic: string | undefined;

    constructor(room: string, about: string, topic: string | undefined) {
        this._room = room
        this._about = about
        this._topic = topic
    }

    public get room(): string {
        return this._room;
    }
    public get about(): string {
        return this._about;
    }
    public get topic(): string | undefined {
        return this._topic;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            about: this._about,
            topic: this._topic !== undefined ? this._topic : undefined
        };
    }

    public with(overrides: {room?: string; about?: string; topic?: string | undefined}): JoinRequest {
        return new JoinRequest(
            'room' in overrides ? overrides.room! : this._room,
            'about' in overrides ? overrides.about! : this._about,
            'topic' in overrides ? overrides.topic! : this._topic
        );
    }

    public static fromPlain(obj: {room: string; about: string; topic: string | undefined}): JoinRequest {
        return new JoinRequest(
            obj.room,
            obj.about,
            obj.topic
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinRequest'
    public baboonTypeIdentifier() {
        return JoinRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return JoinRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return JoinRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return JoinRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): JoinRequest_JsonCodec {
        return JoinRequest_JsonCodec.instance
    }
    public static binCodec(): JoinRequest_UEBACodec {
        return JoinRequest_UEBACodec.instance
    }
}

export class JoinRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JoinRequest): unknown {
        if (this !== JoinRequest_JsonCodec.lazyInstance.value) {
          return JoinRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "about": value.about,
            "topic": value.topic === undefined ? null : value.topic,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JoinRequest {
        if (this !== JoinRequest_JsonCodec .lazyInstance.value) {
            return JoinRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JoinRequest (
            obj["room"] as string,
            obj["about"] as string,
            obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinRequest'
    public baboonTypeIdentifier() {
        return JoinRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JoinRequest_JsonCodec())
    public static get instance(): JoinRequest_JsonCodec {
        return JoinRequest_JsonCodec.lazyInstance.value
    }
}

export class JoinRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JoinRequest, writer: BaboonBinWriter): void {
        if (this !== JoinRequest_UEBACodec.lazyInstance.value) {
            JoinRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.about);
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
                if (value.topic === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.topic);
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
            BinTools.writeString(writer, value.about);
            if (value.topic === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.topic);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JoinRequest {
        if (this !== JoinRequest_UEBACodec .lazyInstance.value) {
            return JoinRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const about = BinTools.readString(reader);
        const topic = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new JoinRequest(
            room,
            about,
            topic,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return JoinRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return JoinRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#JoinRequest'
    public baboonTypeIdentifier() {
        return JoinRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JoinRequest_UEBACodec())
    public static get instance(): JoinRequest_UEBACodec {
        return JoinRequest_UEBACodec.lazyInstance.value
    }
}