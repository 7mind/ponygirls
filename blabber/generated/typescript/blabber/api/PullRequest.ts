import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Activity, Activity_JsonCodec, Activity_UEBACodec} from './Activity.js'

export class PullRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _sessionKey: string;
    private readonly _after: number;
    private readonly _limit: number;
    private readonly _waitMs: number;
    private readonly _activity: Activity;

    constructor(room: string, sessionKey: string, after: number, limit: number, waitMs: number, activity: Activity) {
        this._room = room
        this._sessionKey = sessionKey
        this._after = after
        this._limit = limit
        this._waitMs = waitMs
        this._activity = activity
    }

    public get room(): string {
        return this._room;
    }
    public get sessionKey(): string {
        return this._sessionKey;
    }
    public get after(): number {
        return this._after;
    }
    public get limit(): number {
        return this._limit;
    }
    public get waitMs(): number {
        return this._waitMs;
    }
    public get activity(): Activity {
        return this._activity;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            sessionKey: this._sessionKey,
            after: this._after,
            limit: this._limit,
            waitMs: this._waitMs,
            activity: this._activity
        };
    }

    public with(overrides: {room?: string; sessionKey?: string; after?: number; limit?: number; waitMs?: number; activity?: Activity}): PullRequest {
        return new PullRequest(
            'room' in overrides ? overrides.room! : this._room,
            'sessionKey' in overrides ? overrides.sessionKey! : this._sessionKey,
            'after' in overrides ? overrides.after! : this._after,
            'limit' in overrides ? overrides.limit! : this._limit,
            'waitMs' in overrides ? overrides.waitMs! : this._waitMs,
            'activity' in overrides ? overrides.activity! : this._activity
        );
    }

    public static fromPlain(obj: {room: string; sessionKey: string; after: number; limit: number; waitMs: number; activity: Activity}): PullRequest {
        return new PullRequest(
            obj.room,
            obj.sessionKey,
            obj.after,
            obj.limit,
            obj.waitMs,
            obj.activity
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PullRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PullRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PullRequest'
    public baboonTypeIdentifier() {
        return PullRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return PullRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return PullRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return PullRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): PullRequest_JsonCodec {
        return PullRequest_JsonCodec.instance
    }
    public static binCodec(): PullRequest_UEBACodec {
        return PullRequest_UEBACodec.instance
    }
}

export class PullRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PullRequest): unknown {
        if (this !== PullRequest_JsonCodec.lazyInstance.value) {
          return PullRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "sessionKey": value.sessionKey,
            "after": value.after,
            "limit": value.limit,
            "waitMs": value.waitMs,
            "activity": Activity_JsonCodec.instance.encode(BaboonCodecContext.Default, value.activity),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PullRequest {
        if (this !== PullRequest_JsonCodec .lazyInstance.value) {
            return PullRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PullRequest (
            obj["room"] as string,
            obj["sessionKey"] as string,
            BaboonJsonDecode.i32(obj["after"]),
            BaboonJsonDecode.i32(obj["limit"]),
            BaboonJsonDecode.i32(obj["waitMs"]),
            Activity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["activity"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PullRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PullRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PullRequest'
    public baboonTypeIdentifier() {
        return PullRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PullRequest_JsonCodec())
    public static get instance(): PullRequest_JsonCodec {
        return PullRequest_JsonCodec.lazyInstance.value
    }
}

export class PullRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PullRequest, writer: BaboonBinWriter): void {
        if (this !== PullRequest_UEBACodec.lazyInstance.value) {
            PullRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.after);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.waitMs);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                Activity_UEBACodec.instance.encode(ctx, value.activity, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.room);
            BinTools.writeString(writer, value.sessionKey);
            BinTools.writeI32(writer, value.after);
            BinTools.writeI32(writer, value.limit);
            BinTools.writeI32(writer, value.waitMs);
            Activity_UEBACodec.instance.encode(ctx, value.activity, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PullRequest {
        if (this !== PullRequest_UEBACodec .lazyInstance.value) {
            return PullRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const sessionKey = BinTools.readString(reader);
        const after = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        const waitMs = BinTools.readI32(reader);
        const activity = Activity_UEBACodec.instance.decode(ctx, reader);
        return new PullRequest(
            room,
            sessionKey,
            after,
            limit,
            waitMs,
            activity,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return PullRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return PullRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#PullRequest'
    public baboonTypeIdentifier() {
        return PullRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PullRequest_UEBACodec())
    public static get instance(): PullRequest_UEBACodec {
        return PullRequest_UEBACodec.lazyInstance.value
    }
}