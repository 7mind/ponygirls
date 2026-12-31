import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Accept, Accept_JsonCodec, Accept_UEBACodec} from './Accept.js'
import {AgentInfo, AgentInfo_JsonCodec, AgentInfo_UEBACodec} from './AgentInfo.js'

export class AttachRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _sessionKey: string;
    private readonly _agent: AgentInfo;
    private readonly _nick: string;
    private readonly _about: string;
    private readonly _accept: Accept;
    private readonly _topic: string | undefined;

    constructor(room: string, sessionKey: string, agent: AgentInfo, nick: string, about: string, accept: Accept, topic: string | undefined) {
        this._room = room
        this._sessionKey = sessionKey
        this._agent = agent
        this._nick = nick
        this._about = about
        this._accept = accept
        this._topic = topic
    }

    public get room(): string {
        return this._room;
    }
    public get sessionKey(): string {
        return this._sessionKey;
    }
    public get agent(): AgentInfo {
        return this._agent;
    }
    public get nick(): string {
        return this._nick;
    }
    public get about(): string {
        return this._about;
    }
    public get accept(): Accept {
        return this._accept;
    }
    public get topic(): string | undefined {
        return this._topic;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            sessionKey: this._sessionKey,
            agent: this._agent,
            nick: this._nick,
            about: this._about,
            accept: this._accept,
            topic: this._topic !== undefined ? this._topic : undefined
        };
    }

    public with(overrides: {room?: string; sessionKey?: string; agent?: AgentInfo; nick?: string; about?: string; accept?: Accept; topic?: string | undefined}): AttachRequest {
        return new AttachRequest(
            'room' in overrides ? overrides.room! : this._room,
            'sessionKey' in overrides ? overrides.sessionKey! : this._sessionKey,
            'agent' in overrides ? overrides.agent! : this._agent,
            'nick' in overrides ? overrides.nick! : this._nick,
            'about' in overrides ? overrides.about! : this._about,
            'accept' in overrides ? overrides.accept! : this._accept,
            'topic' in overrides ? overrides.topic! : this._topic
        );
    }

    public static fromPlain(obj: {room: string; sessionKey: string; agent: AgentInfo; nick: string; about: string; accept: Accept; topic: string | undefined}): AttachRequest {
        return new AttachRequest(
            obj.room,
            obj.sessionKey,
            obj.agent,
            obj.nick,
            obj.about,
            obj.accept,
            obj.topic
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AttachRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachRequest'
    public baboonTypeIdentifier() {
        return AttachRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return AttachRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return AttachRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return AttachRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): AttachRequest_JsonCodec {
        return AttachRequest_JsonCodec.instance
    }
    public static binCodec(): AttachRequest_UEBACodec {
        return AttachRequest_UEBACodec.instance
    }
}

export class AttachRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AttachRequest): unknown {
        if (this !== AttachRequest_JsonCodec.lazyInstance.value) {
          return AttachRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "sessionKey": value.sessionKey,
            "agent": AgentInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.agent),
            "nick": value.nick,
            "about": value.about,
            "accept": Accept_JsonCodec.instance.encode(BaboonCodecContext.Default, value.accept),
            "topic": value.topic === undefined ? null : value.topic,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AttachRequest {
        if (this !== AttachRequest_JsonCodec .lazyInstance.value) {
            return AttachRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AttachRequest (
            obj["room"] as string,
            obj["sessionKey"] as string,
            AgentInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["agent"]),
            obj["nick"] as string,
            obj["about"] as string,
            Accept_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["accept"]),
            obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] === undefined || obj["topic"] === null ? undefined : obj["topic"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AttachRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachRequest'
    public baboonTypeIdentifier() {
        return AttachRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AttachRequest_JsonCodec())
    public static get instance(): AttachRequest_JsonCodec {
        return AttachRequest_JsonCodec.lazyInstance.value
    }
}

export class AttachRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AttachRequest, writer: BaboonBinWriter): void {
        if (this !== AttachRequest_UEBACodec.lazyInstance.value) {
            AttachRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                AgentInfo_UEBACodec.instance.encode(ctx, value.agent, buffer);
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
                BinTools.writeString(buffer, value.nick);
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
                
                Accept_UEBACodec.instance.encode(ctx, value.accept, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            BinTools.writeString(writer, value.sessionKey);
            AgentInfo_UEBACodec.instance.encode(ctx, value.agent, writer);
            BinTools.writeString(writer, value.nick);
            BinTools.writeString(writer, value.about);
            Accept_UEBACodec.instance.encode(ctx, value.accept, writer);
            if (value.topic === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.topic);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AttachRequest {
        if (this !== AttachRequest_UEBACodec .lazyInstance.value) {
            return AttachRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const sessionKey = BinTools.readString(reader);
        const agent = AgentInfo_UEBACodec.instance.decode(ctx, reader);
        const nick = BinTools.readString(reader);
        const about = BinTools.readString(reader);
        const accept = Accept_UEBACodec.instance.decode(ctx, reader);
        const topic = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new AttachRequest(
            room,
            sessionKey,
            agent,
            nick,
            about,
            accept,
            topic,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return AttachRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return AttachRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#AttachRequest'
    public baboonTypeIdentifier() {
        return AttachRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AttachRequest_UEBACodec())
    public static get instance(): AttachRequest_UEBACodec {
        return AttachRequest_UEBACodec.lazyInstance.value
    }
}