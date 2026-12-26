import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {Message, Message_JsonCodec} from './Message.js'

export class HistoryResult implements BaboonGeneratedLatest {
    private readonly _messages: Array<Message>;
    private readonly _head: number;
    private readonly _next: number;

    constructor(messages: Array<Message>, head: number, next: number) {
        this._messages = messages
        this._head = head
        this._next = next
    }

    public get messages(): Array<Message> {
        return this._messages;
    }
    public get head(): number {
        return this._head;
    }
    public get next(): number {
        return this._next;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messages: this._messages,
            head: this._head,
            next: this._next
        };
    }

    public with(overrides: {messages?: Array<Message>; head?: number; next?: number}): HistoryResult {
        return new HistoryResult(
            'messages' in overrides ? overrides.messages! : this._messages,
            'head' in overrides ? overrides.head! : this._head,
            'next' in overrides ? overrides.next! : this._next
        );
    }

    public static fromPlain(obj: {messages: Array<Message>; head: number; next: number}): HistoryResult {
        return new HistoryResult(
            obj.messages,
            obj.head,
            obj.next
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return HistoryResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return HistoryResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return HistoryResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): HistoryResult_JsonCodec {
        return HistoryResult_JsonCodec.instance
    }
}

export class HistoryResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: HistoryResult): unknown {
        if (this !== HistoryResult_JsonCodec.lazyInstance.value) {
          return HistoryResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "messages": Array.from(value.messages).map(item => Message_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "head": value.head,
            "next": value.next,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): HistoryResult {
        if (this !== HistoryResult_JsonCodec .lazyInstance.value) {
            return HistoryResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new HistoryResult (
            (obj["messages"] as unknown[]).map(item => Message_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["head"]),
            BaboonJsonDecode.i32(obj["next"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryResult'
    public baboonTypeIdentifier() {
        return HistoryResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryResult_JsonCodec())
    public static get instance(): HistoryResult_JsonCodec {
        return HistoryResult_JsonCodec.lazyInstance.value
    }
}