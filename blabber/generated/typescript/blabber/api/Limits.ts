import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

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