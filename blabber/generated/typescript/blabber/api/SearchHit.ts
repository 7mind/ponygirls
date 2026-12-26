import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {Message, Message_JsonCodec} from './Message.js'

export class SearchHit implements BaboonGeneratedLatest {
    private readonly _message: Message;
    private readonly _chunkStart: number;
    private readonly _chunkEnd: number;
    private readonly _score: number;

    constructor(message: Message, chunkStart: number, chunkEnd: number, score: number) {
        this._message = message
        this._chunkStart = chunkStart
        this._chunkEnd = chunkEnd
        this._score = score
    }

    public get message(): Message {
        return this._message;
    }
    public get chunkStart(): number {
        return this._chunkStart;
    }
    public get chunkEnd(): number {
        return this._chunkEnd;
    }
    public get score(): number {
        return this._score;
    }

    public toJSON(): Record<string, unknown> {
        return {
            message: this._message,
            chunkStart: this._chunkStart,
            chunkEnd: this._chunkEnd,
            score: this._score
        };
    }

    public with(overrides: {message?: Message; chunkStart?: number; chunkEnd?: number; score?: number}): SearchHit {
        return new SearchHit(
            'message' in overrides ? overrides.message! : this._message,
            'chunkStart' in overrides ? overrides.chunkStart! : this._chunkStart,
            'chunkEnd' in overrides ? overrides.chunkEnd! : this._chunkEnd,
            'score' in overrides ? overrides.score! : this._score
        );
    }

    public static fromPlain(obj: {message: Message; chunkStart: number; chunkEnd: number; score: number}): SearchHit {
        return new SearchHit(
            obj.message,
            obj.chunkStart,
            obj.chunkEnd,
            obj.score
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchHit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchHit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchHit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchHit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SearchHit.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.instance
    }
}

export class SearchHit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchHit): unknown {
        if (this !== SearchHit_JsonCodec.lazyInstance.value) {
          return SearchHit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "message": Message_JsonCodec.instance.encode(BaboonCodecContext.Default, value.message),
            "chunkStart": value.chunkStart,
            "chunkEnd": value.chunkEnd,
            "score": value.score,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchHit {
        if (this !== SearchHit_JsonCodec .lazyInstance.value) {
            return SearchHit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchHit (
            Message_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["message"]),
            BaboonJsonDecode.i32(obj["chunkStart"]),
            BaboonJsonDecode.i32(obj["chunkEnd"]),
            obj["score"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchHit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchHit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchHit'
    public baboonTypeIdentifier() {
        return SearchHit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchHit_JsonCodec())
    public static get instance(): SearchHit_JsonCodec {
        return SearchHit_JsonCodec.lazyInstance.value
    }
}