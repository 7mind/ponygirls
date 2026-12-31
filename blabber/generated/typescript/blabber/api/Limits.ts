import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Limits implements BaboonGeneratedLatest {
    private readonly _bodyBytes: number;
    private readonly _recipients: number;
    private readonly _postsPerMinute: number;
    private readonly _duplicateWindowMs: number;
    private readonly _participantsPerRoom: number;
    private readonly _aboutChars: number;
    private readonly _topicChars: number;
    private readonly _pullLimit: number;
    private readonly _pullWaitMs: number;
    private readonly _historyLimit: number;

    constructor(bodyBytes: number, recipients: number, postsPerMinute: number, duplicateWindowMs: number, participantsPerRoom: number, aboutChars: number, topicChars: number, pullLimit: number, pullWaitMs: number, historyLimit: number) {
        this._bodyBytes = bodyBytes
        this._recipients = recipients
        this._postsPerMinute = postsPerMinute
        this._duplicateWindowMs = duplicateWindowMs
        this._participantsPerRoom = participantsPerRoom
        this._aboutChars = aboutChars
        this._topicChars = topicChars
        this._pullLimit = pullLimit
        this._pullWaitMs = pullWaitMs
        this._historyLimit = historyLimit
    }

    public get bodyBytes(): number {
        return this._bodyBytes;
    }
    public get recipients(): number {
        return this._recipients;
    }
    public get postsPerMinute(): number {
        return this._postsPerMinute;
    }
    public get duplicateWindowMs(): number {
        return this._duplicateWindowMs;
    }
    public get participantsPerRoom(): number {
        return this._participantsPerRoom;
    }
    public get aboutChars(): number {
        return this._aboutChars;
    }
    public get topicChars(): number {
        return this._topicChars;
    }
    public get pullLimit(): number {
        return this._pullLimit;
    }
    public get pullWaitMs(): number {
        return this._pullWaitMs;
    }
    public get historyLimit(): number {
        return this._historyLimit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            bodyBytes: this._bodyBytes,
            recipients: this._recipients,
            postsPerMinute: this._postsPerMinute,
            duplicateWindowMs: this._duplicateWindowMs,
            participantsPerRoom: this._participantsPerRoom,
            aboutChars: this._aboutChars,
            topicChars: this._topicChars,
            pullLimit: this._pullLimit,
            pullWaitMs: this._pullWaitMs,
            historyLimit: this._historyLimit
        };
    }

    public with(overrides: {bodyBytes?: number; recipients?: number; postsPerMinute?: number; duplicateWindowMs?: number; participantsPerRoom?: number; aboutChars?: number; topicChars?: number; pullLimit?: number; pullWaitMs?: number; historyLimit?: number}): Limits {
        return new Limits(
            'bodyBytes' in overrides ? overrides.bodyBytes! : this._bodyBytes,
            'recipients' in overrides ? overrides.recipients! : this._recipients,
            'postsPerMinute' in overrides ? overrides.postsPerMinute! : this._postsPerMinute,
            'duplicateWindowMs' in overrides ? overrides.duplicateWindowMs! : this._duplicateWindowMs,
            'participantsPerRoom' in overrides ? overrides.participantsPerRoom! : this._participantsPerRoom,
            'aboutChars' in overrides ? overrides.aboutChars! : this._aboutChars,
            'topicChars' in overrides ? overrides.topicChars! : this._topicChars,
            'pullLimit' in overrides ? overrides.pullLimit! : this._pullLimit,
            'pullWaitMs' in overrides ? overrides.pullWaitMs! : this._pullWaitMs,
            'historyLimit' in overrides ? overrides.historyLimit! : this._historyLimit
        );
    }

    public static fromPlain(obj: {bodyBytes: number; recipients: number; postsPerMinute: number; duplicateWindowMs: number; participantsPerRoom: number; aboutChars: number; topicChars: number; pullLimit: number; pullWaitMs: number; historyLimit: number}): Limits {
        return new Limits(
            obj.bodyBytes,
            obj.recipients,
            obj.postsPerMinute,
            obj.duplicateWindowMs,
            obj.participantsPerRoom,
            obj.aboutChars,
            obj.topicChars,
            obj.pullLimit,
            obj.pullWaitMs,
            obj.historyLimit
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Limits.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Limits.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Limits'
    public baboonTypeIdentifier() {
        return Limits.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return Limits.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return Limits.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return Limits.BaboonMinReaderVersions
    }
    public static jsonCodec(): Limits_JsonCodec {
        return Limits_JsonCodec.instance
    }
    public static binCodec(): Limits_UEBACodec {
        return Limits_UEBACodec.instance
    }
}

export class Limits_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Limits): unknown {
        if (this !== Limits_JsonCodec.lazyInstance.value) {
          return Limits_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "bodyBytes": value.bodyBytes,
            "recipients": value.recipients,
            "postsPerMinute": value.postsPerMinute,
            "duplicateWindowMs": value.duplicateWindowMs,
            "participantsPerRoom": value.participantsPerRoom,
            "aboutChars": value.aboutChars,
            "topicChars": value.topicChars,
            "pullLimit": value.pullLimit,
            "pullWaitMs": value.pullWaitMs,
            "historyLimit": value.historyLimit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Limits {
        if (this !== Limits_JsonCodec .lazyInstance.value) {
            return Limits_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Limits (
            BaboonJsonDecode.i32(obj["bodyBytes"]),
            BaboonJsonDecode.i32(obj["recipients"]),
            BaboonJsonDecode.i32(obj["postsPerMinute"]),
            BaboonJsonDecode.i32(obj["duplicateWindowMs"]),
            BaboonJsonDecode.i32(obj["participantsPerRoom"]),
            BaboonJsonDecode.i32(obj["aboutChars"]),
            BaboonJsonDecode.i32(obj["topicChars"]),
            BaboonJsonDecode.i32(obj["pullLimit"]),
            BaboonJsonDecode.i32(obj["pullWaitMs"]),
            BaboonJsonDecode.i32(obj["historyLimit"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Limits_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Limits_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Limits'
    public baboonTypeIdentifier() {
        return Limits_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Limits_JsonCodec())
    public static get instance(): Limits_JsonCodec {
        return Limits_JsonCodec.lazyInstance.value
    }
}

export class Limits_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Limits, writer: BaboonBinWriter): void {
        if (this !== Limits_UEBACodec.lazyInstance.value) {
            Limits_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.bodyBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.recipients);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.postsPerMinute);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.duplicateWindowMs);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.participantsPerRoom);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.aboutChars);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.topicChars);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.pullLimit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.pullWaitMs);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.historyLimit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.bodyBytes);
            BinTools.writeI32(writer, value.recipients);
            BinTools.writeI32(writer, value.postsPerMinute);
            BinTools.writeI32(writer, value.duplicateWindowMs);
            BinTools.writeI32(writer, value.participantsPerRoom);
            BinTools.writeI32(writer, value.aboutChars);
            BinTools.writeI32(writer, value.topicChars);
            BinTools.writeI32(writer, value.pullLimit);
            BinTools.writeI32(writer, value.pullWaitMs);
            BinTools.writeI32(writer, value.historyLimit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Limits {
        if (this !== Limits_UEBACodec .lazyInstance.value) {
            return Limits_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const bodyBytes = BinTools.readI32(reader);
        const recipients = BinTools.readI32(reader);
        const postsPerMinute = BinTools.readI32(reader);
        const duplicateWindowMs = BinTools.readI32(reader);
        const participantsPerRoom = BinTools.readI32(reader);
        const aboutChars = BinTools.readI32(reader);
        const topicChars = BinTools.readI32(reader);
        const pullLimit = BinTools.readI32(reader);
        const pullWaitMs = BinTools.readI32(reader);
        const historyLimit = BinTools.readI32(reader);
        return new Limits(
            bodyBytes,
            recipients,
            postsPerMinute,
            duplicateWindowMs,
            participantsPerRoom,
            aboutChars,
            topicChars,
            pullLimit,
            pullWaitMs,
            historyLimit,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Limits_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Limits_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Limits'
    public baboonTypeIdentifier() {
        return Limits_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Limits_UEBACodec())
    public static get instance(): Limits_UEBACodec {
        return Limits_UEBACodec.lazyInstance.value
    }
}