import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export class SayRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _to: Array<string>;
    private readonly _body: string;
    private readonly _replyTo: number | undefined;
    private readonly _requestId: string;

    constructor(room: string, to: Array<string>, body: string, replyTo: number | undefined, requestId: string) {
        this._room = room
        this._to = to
        this._body = body
        this._replyTo = replyTo
        this._requestId = requestId
    }

    public get room(): string {
        return this._room;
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
            to: this._to,
            body: this._body,
            replyTo: this._replyTo !== undefined ? this._replyTo : undefined,
            requestId: this._requestId
        };
    }

    public with(overrides: {room?: string; to?: Array<string>; body?: string; replyTo?: number | undefined; requestId?: string}): SayRequest {
        return new SayRequest(
            'room' in overrides ? overrides.room! : this._room,
            'to' in overrides ? overrides.to! : this._to,
            'body' in overrides ? overrides.body! : this._body,
            'replyTo' in overrides ? overrides.replyTo! : this._replyTo,
            'requestId' in overrides ? overrides.requestId! : this._requestId
        );
    }

    public static fromPlain(obj: {room: string; to: Array<string>; body: string; replyTo: number | undefined; requestId: string}): SayRequest {
        return new SayRequest(
            obj.room,
            obj.to,
            obj.body,
            obj.replyTo,
            obj.requestId
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SayRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SayRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SayRequest'
    public baboonTypeIdentifier() {
        return SayRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SayRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SayRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SayRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SayRequest_JsonCodec {
        return SayRequest_JsonCodec.instance
    }
}

export class SayRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SayRequest): unknown {
        if (this !== SayRequest_JsonCodec.lazyInstance.value) {
          return SayRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "to": Array.from(value.to),
            "body": value.body,
            "replyTo": value.replyTo === undefined ? null : value.replyTo,
            "requestId": value.requestId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SayRequest {
        if (this !== SayRequest_JsonCodec .lazyInstance.value) {
            return SayRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SayRequest (
            obj["room"] as string,
            (obj["to"] as unknown[]).map(item => item as string),
            obj["body"] as string,
            obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : BaboonJsonDecode.i32(obj["replyTo"]),
            obj["requestId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SayRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SayRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SayRequest'
    public baboonTypeIdentifier() {
        return SayRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SayRequest_JsonCodec())
    public static get instance(): SayRequest_JsonCodec {
        return SayRequest_JsonCodec.lazyInstance.value
    }
}