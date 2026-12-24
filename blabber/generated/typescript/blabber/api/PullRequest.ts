import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {Activity, Activity_JsonCodec} from './Activity.js'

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