import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {AgentInfo, AgentInfo_JsonCodec} from './AgentInfo.js'
import {MessageKind, MessageKind_JsonCodec} from './MessageKind.js'

export class Message implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _seq: number;
    private readonly _kind: MessageKind;
    private readonly _sender: string;
    private readonly _agent: AgentInfo;
    private readonly _to: Array<string>;
    private readonly _body: string;
    private readonly _replyTo: number | undefined;
    private readonly _createdAt: string;

    constructor(room: string, seq: number, kind: MessageKind, sender: string, agent: AgentInfo, to: Array<string>, body: string, replyTo: number | undefined, createdAt: string) {
        this._room = room
        this._seq = seq
        this._kind = kind
        this._sender = sender
        this._agent = agent
        this._to = to
        this._body = body
        this._replyTo = replyTo
        this._createdAt = createdAt
    }

    public get room(): string {
        return this._room;
    }
    public get seq(): number {
        return this._seq;
    }
    public get kind(): MessageKind {
        return this._kind;
    }
    public get sender(): string {
        return this._sender;
    }
    public get agent(): AgentInfo {
        return this._agent;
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
    public get createdAt(): string {
        return this._createdAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            seq: this._seq,
            kind: this._kind,
            sender: this._sender,
            agent: this._agent,
            to: this._to,
            body: this._body,
            replyTo: this._replyTo !== undefined ? this._replyTo : undefined,
            createdAt: this._createdAt
        };
    }

    public with(overrides: {room?: string; seq?: number; kind?: MessageKind; sender?: string; agent?: AgentInfo; to?: Array<string>; body?: string; replyTo?: number | undefined; createdAt?: string}): Message {
        return new Message(
            'room' in overrides ? overrides.room! : this._room,
            'seq' in overrides ? overrides.seq! : this._seq,
            'kind' in overrides ? overrides.kind! : this._kind,
            'sender' in overrides ? overrides.sender! : this._sender,
            'agent' in overrides ? overrides.agent! : this._agent,
            'to' in overrides ? overrides.to! : this._to,
            'body' in overrides ? overrides.body! : this._body,
            'replyTo' in overrides ? overrides.replyTo! : this._replyTo,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt
        );
    }

    public static fromPlain(obj: {room: string; seq: number; kind: MessageKind; sender: string; agent: AgentInfo; to: Array<string>; body: string; replyTo: number | undefined; createdAt: string}): Message {
        return new Message(
            obj.room,
            obj.seq,
            obj.kind,
            obj.sender,
            obj.agent,
            obj.to,
            obj.body,
            obj.replyTo,
            obj.createdAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Message.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Message.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Message'
    public baboonTypeIdentifier() {
        return Message.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Message.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Message.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Message.BaboonMinReaderVersions
    }
    public static jsonCodec(): Message_JsonCodec {
        return Message_JsonCodec.instance
    }
}

export class Message_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Message): unknown {
        if (this !== Message_JsonCodec.lazyInstance.value) {
          return Message_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "seq": value.seq,
            "kind": MessageKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "sender": value.sender,
            "agent": AgentInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.agent),
            "to": Array.from(value.to),
            "body": value.body,
            "replyTo": value.replyTo === undefined ? null : value.replyTo,
            "createdAt": value.createdAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Message {
        if (this !== Message_JsonCodec .lazyInstance.value) {
            return Message_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Message (
            obj["room"] as string,
            obj["seq"] as number,
            MessageKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["sender"] as string,
            AgentInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["agent"]),
            (obj["to"] as unknown[]).map(item => item as string),
            obj["body"] as string,
            obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : obj["replyTo"] as number,
            obj["createdAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Message_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Message_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Message'
    public baboonTypeIdentifier() {
        return Message_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Message_JsonCodec())
    public static get instance(): Message_JsonCodec {
        return Message_JsonCodec.lazyInstance.value
    }
}