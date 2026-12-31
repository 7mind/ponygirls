import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {AgentInfo, AgentInfo_JsonCodec, AgentInfo_UEBACodec} from './AgentInfo.js'
import {MessageKind, MessageKind_JsonCodec, MessageKind_UEBACodec} from './MessageKind.js'
import {ParticipantKind, ParticipantKind_JsonCodec, ParticipantKind_UEBACodec} from './ParticipantKind.js'
import {SystemEvent, SystemEvent_JsonCodec, SystemEvent_UEBACodec} from './SystemEvent.js'

export class Message implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _seq: number;
    private readonly _kind: MessageKind;
    private readonly _actor: string;
    private readonly _sender: string | undefined;
    private readonly _senderKind: ParticipantKind | undefined;
    private readonly _agent: AgentInfo | undefined;
    private readonly _event: SystemEvent | undefined;
    private readonly _to: Array<string>;
    private readonly _body: string;
    private readonly _replyTo: number | undefined;
    private readonly _createdAt: string;

    constructor(room: string, seq: number, kind: MessageKind, actor: string, sender: string | undefined, senderKind: ParticipantKind | undefined, agent: AgentInfo | undefined, event: SystemEvent | undefined, to: Array<string>, body: string, replyTo: number | undefined, createdAt: string) {
        this._room = room
        this._seq = seq
        this._kind = kind
        this._actor = actor
        this._sender = sender
        this._senderKind = senderKind
        this._agent = agent
        this._event = event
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
    public get actor(): string {
        return this._actor;
    }
    public get sender(): string | undefined {
        return this._sender;
    }
    public get senderKind(): ParticipantKind | undefined {
        return this._senderKind;
    }
    public get agent(): AgentInfo | undefined {
        return this._agent;
    }
    public get event(): SystemEvent | undefined {
        return this._event;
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
            actor: this._actor,
            sender: this._sender !== undefined ? this._sender : undefined,
            senderKind: this._senderKind !== undefined ? this._senderKind : undefined,
            agent: this._agent !== undefined ? this._agent : undefined,
            event: this._event !== undefined ? this._event : undefined,
            to: this._to,
            body: this._body,
            replyTo: this._replyTo !== undefined ? this._replyTo : undefined,
            createdAt: this._createdAt
        };
    }

    public with(overrides: {room?: string; seq?: number; kind?: MessageKind; actor?: string; sender?: string | undefined; senderKind?: ParticipantKind | undefined; agent?: AgentInfo | undefined; event?: SystemEvent | undefined; to?: Array<string>; body?: string; replyTo?: number | undefined; createdAt?: string}): Message {
        return new Message(
            'room' in overrides ? overrides.room! : this._room,
            'seq' in overrides ? overrides.seq! : this._seq,
            'kind' in overrides ? overrides.kind! : this._kind,
            'actor' in overrides ? overrides.actor! : this._actor,
            'sender' in overrides ? overrides.sender! : this._sender,
            'senderKind' in overrides ? overrides.senderKind! : this._senderKind,
            'agent' in overrides ? overrides.agent! : this._agent,
            'event' in overrides ? overrides.event! : this._event,
            'to' in overrides ? overrides.to! : this._to,
            'body' in overrides ? overrides.body! : this._body,
            'replyTo' in overrides ? overrides.replyTo! : this._replyTo,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt
        );
    }

    public static fromPlain(obj: {room: string; seq: number; kind: MessageKind; actor: string; sender: string | undefined; senderKind: ParticipantKind | undefined; agent: AgentInfo | undefined; event: SystemEvent | undefined; to: Array<string>; body: string; replyTo: number | undefined; createdAt: string}): Message {
        return new Message(
            obj.room,
            obj.seq,
            obj.kind,
            obj.actor,
            obj.sender,
            obj.senderKind,
            obj.agent,
            obj.event,
            obj.to,
            obj.body,
            obj.replyTo,
            obj.createdAt
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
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
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return Message.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return Message.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return Message.BaboonMinReaderVersions
    }
    public static jsonCodec(): Message_JsonCodec {
        return Message_JsonCodec.instance
    }
    public static binCodec(): Message_UEBACodec {
        return Message_UEBACodec.instance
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
            "actor": value.actor,
            "sender": value.sender === undefined ? null : value.sender,
            "senderKind": value.senderKind === undefined ? null : ParticipantKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.senderKind),
            "agent": value.agent === undefined ? null : AgentInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.agent),
            "event": value.event === undefined ? null : SystemEvent_JsonCodec.instance.encode(BaboonCodecContext.Default, value.event),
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
            BaboonJsonDecode.i32(obj["seq"]),
            MessageKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["actor"] as string,
            obj["sender"] === undefined || obj["sender"] === null ? undefined : obj["sender"] === undefined || obj["sender"] === null ? undefined : obj["sender"] as string,
            obj["senderKind"] === undefined || obj["senderKind"] === null ? undefined : obj["senderKind"] === undefined || obj["senderKind"] === null ? undefined : ParticipantKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["senderKind"]),
            obj["agent"] === undefined || obj["agent"] === null ? undefined : obj["agent"] === undefined || obj["agent"] === null ? undefined : AgentInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["agent"]),
            obj["event"] === undefined || obj["event"] === null ? undefined : obj["event"] === undefined || obj["event"] === null ? undefined : SystemEvent_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["event"]),
            (obj["to"] as unknown[]).map(item => item as string),
            obj["body"] as string,
            obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : obj["replyTo"] === undefined || obj["replyTo"] === null ? undefined : BaboonJsonDecode.i32(obj["replyTo"]),
            obj["createdAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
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

export class Message_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Message, writer: BaboonBinWriter): void {
        if (this !== Message_UEBACodec.lazyInstance.value) {
            Message_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.seq);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                MessageKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.actor);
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
                if (value.sender === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.sender);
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
                if (value.senderKind === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ParticipantKind_UEBACodec.instance.encode(ctx, value.senderKind, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.agent === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                AgentInfo_UEBACodec.instance.encode(ctx, value.agent, buffer);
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
                if (value.event === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                SystemEvent_UEBACodec.instance.encode(ctx, value.event, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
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
                BinTools.writeString(buffer, value.createdAt);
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
            BinTools.writeI32(writer, value.seq);
            MessageKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            BinTools.writeString(writer, value.actor);
            if (value.sender === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.sender);
            }
            if (value.senderKind === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ParticipantKind_UEBACodec.instance.encode(ctx, value.senderKind, writer);
            }
            if (value.agent === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                AgentInfo_UEBACodec.instance.encode(ctx, value.agent, writer);
            }
            if (value.event === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                SystemEvent_UEBACodec.instance.encode(ctx, value.event, writer);
            }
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
            BinTools.writeString(writer, value.createdAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Message {
        if (this !== Message_UEBACodec .lazyInstance.value) {
            return Message_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 10);
        if (ctx.useIndices && indexCount !== 10) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const seq = BinTools.readI32(reader);
        const kind = MessageKind_UEBACodec.instance.decode(ctx, reader);
        const actor = BinTools.readString(reader);
        const sender = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const senderKind = (!BinTools.readBool(reader) ? undefined : ParticipantKind_UEBACodec.instance.decode(ctx, reader));
        const agent = (!BinTools.readBool(reader) ? undefined : AgentInfo_UEBACodec.instance.decode(ctx, reader));
        const event = (!BinTools.readBool(reader) ? undefined : SystemEvent_UEBACodec.instance.decode(ctx, reader));
        const to = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const body = BinTools.readString(reader);
        const replyTo = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const createdAt = BinTools.readString(reader);
        return new Message(
            room,
            seq,
            kind,
            actor,
            sender,
            senderKind,
            agent,
            event,
            to,
            body,
            replyTo,
            createdAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Message_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Message_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Message'
    public baboonTypeIdentifier() {
        return Message_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Message_UEBACodec())
    public static get instance(): Message_UEBACodec {
        return Message_UEBACodec.lazyInstance.value
    }
}