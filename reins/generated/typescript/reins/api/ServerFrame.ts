import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Command, Command_JsonCodec, Command_UEBACodec} from './Command.js'
import {Entry, Entry_JsonCodec, Entry_UEBACodec} from './Entry.js'
import {Result, Result_JsonCodec, Result_UEBACodec} from './Result.js'
import {Session, Session_JsonCodec, Session_UEBACodec} from './Session.js'

export type ServerFrame = ServerFrame_Roster | ServerFrame_Dispatch | ServerFrame_Reply | ServerFrame_Transcript

export const ServerFrame = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#ServerFrame',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#ServerFrame',
    jsonCodec(): ServerFrame_JsonCodec {
        return ServerFrame_JsonCodec.instance
    },
    binCodec(): ServerFrame_UEBACodec {
        return ServerFrame_UEBACodec.instance
    }
} as const

export class ServerFrame_Roster implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ServerFrame]#Roster' as const;
    private readonly _sessions: Array<Session>;

    constructor(sessions: Array<Session>) {
        this._sessions = sessions
    }

    public get sessions(): Array<Session> {
        return this._sessions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessions: this._sessions
        };
    }

    public with(overrides: {sessions?: Array<Session>}): ServerFrame_Roster {
        return new ServerFrame_Roster(
            'sessions' in overrides ? overrides.sessions! : this._sessions
        );
    }

    public static fromPlain(obj: {sessions: Array<Session>}): ServerFrame_Roster {
        return new ServerFrame_Roster(
            obj.sessions
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Roster.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Roster.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Roster'
    public baboonTypeIdentifier() {
        return ServerFrame_Roster.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ServerFrame_Roster.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ServerFrame_Roster.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ServerFrame_Roster.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Roster.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ServerFrame_Roster_JsonCodec {
        return ServerFrame_Roster_JsonCodec.instance
    }
    public static binCodec(): ServerFrame_Roster_UEBACodec {
        return ServerFrame_Roster_UEBACodec.instance
    }
}

export class ServerFrame_Roster_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Roster): unknown {
        if (this !== ServerFrame_Roster_JsonCodec.lazyInstance.value) {
          return ServerFrame_Roster_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessions": Array.from(value.sessions).map(item => Session_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ServerFrame_Roster {
        if (this !== ServerFrame_Roster_JsonCodec .lazyInstance.value) {
            return ServerFrame_Roster_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ServerFrame_Roster (
            (obj["sessions"] as unknown[]).map(item => Session_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Roster_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Roster_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Roster'
    public baboonTypeIdentifier() {
        return ServerFrame_Roster_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Roster_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Roster_JsonCodec())
    public static get instance(): ServerFrame_Roster_JsonCodec {
        return ServerFrame_Roster_JsonCodec.lazyInstance.value
    }
}

export class ServerFrame_Roster_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Roster, writer: BaboonBinWriter): void {
        if (this !== ServerFrame_Roster_UEBACodec.lazyInstance.value) {
            ServerFrame_Roster_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.sessions).length);
            for (const item of value.sessions) {
                Session_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.sessions).length);
            for (const item of value.sessions) {
                Session_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ServerFrame_Roster {
        if (this !== ServerFrame_Roster_UEBACodec .lazyInstance.value) {
            return ServerFrame_Roster_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessions = Array.from({ length: BinTools.readCount(reader) }, () => Session_UEBACodec.instance.decode(ctx, reader));
        return new ServerFrame_Roster(
            sessions,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Roster_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Roster_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Roster'
    public baboonTypeIdentifier() {
        return ServerFrame_Roster_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Roster_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Roster_UEBACodec())
    public static get instance(): ServerFrame_Roster_UEBACodec {
        return ServerFrame_Roster_UEBACodec.lazyInstance.value
    }
}

export class ServerFrame_Dispatch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ServerFrame]#Dispatch' as const;
    private readonly _ticket: string;
    private readonly _command: Command;

    constructor(ticket: string, command: Command) {
        this._ticket = ticket
        this._command = command
    }

    public get ticket(): string {
        return this._ticket;
    }
    public get command(): Command {
        return this._command;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ticket: this._ticket,
            command: this._command
        };
    }

    public with(overrides: {ticket?: string; command?: Command}): ServerFrame_Dispatch {
        return new ServerFrame_Dispatch(
            'ticket' in overrides ? overrides.ticket! : this._ticket,
            'command' in overrides ? overrides.command! : this._command
        );
    }

    public static fromPlain(obj: {ticket: string; command: Command}): ServerFrame_Dispatch {
        return new ServerFrame_Dispatch(
            obj.ticket,
            obj.command
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Dispatch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Dispatch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Dispatch'
    public baboonTypeIdentifier() {
        return ServerFrame_Dispatch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ServerFrame_Dispatch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ServerFrame_Dispatch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ServerFrame_Dispatch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Dispatch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ServerFrame_Dispatch_JsonCodec {
        return ServerFrame_Dispatch_JsonCodec.instance
    }
    public static binCodec(): ServerFrame_Dispatch_UEBACodec {
        return ServerFrame_Dispatch_UEBACodec.instance
    }
}

export class ServerFrame_Dispatch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Dispatch): unknown {
        if (this !== ServerFrame_Dispatch_JsonCodec.lazyInstance.value) {
          return ServerFrame_Dispatch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ticket": value.ticket,
            "command": Command_JsonCodec.instance.encode(BaboonCodecContext.Default, value.command),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ServerFrame_Dispatch {
        if (this !== ServerFrame_Dispatch_JsonCodec .lazyInstance.value) {
            return ServerFrame_Dispatch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ServerFrame_Dispatch (
            obj["ticket"] as string,
            Command_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["command"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Dispatch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Dispatch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Dispatch'
    public baboonTypeIdentifier() {
        return ServerFrame_Dispatch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Dispatch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Dispatch_JsonCodec())
    public static get instance(): ServerFrame_Dispatch_JsonCodec {
        return ServerFrame_Dispatch_JsonCodec.lazyInstance.value
    }
}

export class ServerFrame_Dispatch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Dispatch, writer: BaboonBinWriter): void {
        if (this !== ServerFrame_Dispatch_UEBACodec.lazyInstance.value) {
            ServerFrame_Dispatch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.ticket);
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
                Command_UEBACodec.instance.encode(ctx, value.command, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.ticket);
            Command_UEBACodec.instance.encode(ctx, value.command, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ServerFrame_Dispatch {
        if (this !== ServerFrame_Dispatch_UEBACodec .lazyInstance.value) {
            return ServerFrame_Dispatch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ticket = BinTools.readString(reader);
        const command = Command_UEBACodec.instance.decode(ctx, reader);
        return new ServerFrame_Dispatch(
            ticket,
            command,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Dispatch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Dispatch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Dispatch'
    public baboonTypeIdentifier() {
        return ServerFrame_Dispatch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Dispatch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Dispatch_UEBACodec())
    public static get instance(): ServerFrame_Dispatch_UEBACodec {
        return ServerFrame_Dispatch_UEBACodec.lazyInstance.value
    }
}

export class ServerFrame_Reply implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ServerFrame]#Reply' as const;
    private readonly _id: number;
    private readonly _result: Result;

    constructor(id: number, result: Result) {
        this._id = id
        this._result = result
    }

    public get id(): number {
        return this._id;
    }
    public get result(): Result {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            result: this._result
        };
    }

    public with(overrides: {id?: number; result?: Result}): ServerFrame_Reply {
        return new ServerFrame_Reply(
            'id' in overrides ? overrides.id! : this._id,
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {id: number; result: Result}): ServerFrame_Reply {
        return new ServerFrame_Reply(
            obj.id,
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Reply.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Reply.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Reply'
    public baboonTypeIdentifier() {
        return ServerFrame_Reply.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ServerFrame_Reply.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ServerFrame_Reply.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ServerFrame_Reply.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Reply.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ServerFrame_Reply_JsonCodec {
        return ServerFrame_Reply_JsonCodec.instance
    }
    public static binCodec(): ServerFrame_Reply_UEBACodec {
        return ServerFrame_Reply_UEBACodec.instance
    }
}

export class ServerFrame_Reply_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Reply): unknown {
        if (this !== ServerFrame_Reply_JsonCodec.lazyInstance.value) {
          return ServerFrame_Reply_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "result": Result_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ServerFrame_Reply {
        if (this !== ServerFrame_Reply_JsonCodec .lazyInstance.value) {
            return ServerFrame_Reply_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ServerFrame_Reply (
            BaboonJsonDecode.i32(obj["id"]),
            Result_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Reply_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Reply_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Reply'
    public baboonTypeIdentifier() {
        return ServerFrame_Reply_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Reply_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Reply_JsonCodec())
    public static get instance(): ServerFrame_Reply_JsonCodec {
        return ServerFrame_Reply_JsonCodec.lazyInstance.value
    }
}

export class ServerFrame_Reply_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Reply, writer: BaboonBinWriter): void {
        if (this !== ServerFrame_Reply_UEBACodec.lazyInstance.value) {
            ServerFrame_Reply_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Result_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.id);
            Result_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ServerFrame_Reply {
        if (this !== ServerFrame_Reply_UEBACodec .lazyInstance.value) {
            return ServerFrame_Reply_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readI32(reader);
        const result = Result_UEBACodec.instance.decode(ctx, reader);
        return new ServerFrame_Reply(
            id,
            result,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Reply_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Reply_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Reply'
    public baboonTypeIdentifier() {
        return ServerFrame_Reply_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Reply_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Reply_UEBACodec())
    public static get instance(): ServerFrame_Reply_UEBACodec {
        return ServerFrame_Reply_UEBACodec.lazyInstance.value
    }
}

export class ServerFrame_Transcript implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ServerFrame]#Transcript' as const;
    private readonly _route: string;
    private readonly _reset: boolean;
    private readonly _entries: Array<Entry>;

    constructor(route: string, reset: boolean, entries: Array<Entry>) {
        this._route = route
        this._reset = reset
        this._entries = entries
    }

    public get route(): string {
        return this._route;
    }
    public get reset(): boolean {
        return this._reset;
    }
    public get entries(): Array<Entry> {
        return this._entries;
    }

    public toJSON(): Record<string, unknown> {
        return {
            route: this._route,
            reset: this._reset,
            entries: this._entries
        };
    }

    public with(overrides: {route?: string; reset?: boolean; entries?: Array<Entry>}): ServerFrame_Transcript {
        return new ServerFrame_Transcript(
            'route' in overrides ? overrides.route! : this._route,
            'reset' in overrides ? overrides.reset! : this._reset,
            'entries' in overrides ? overrides.entries! : this._entries
        );
    }

    public static fromPlain(obj: {route: string; reset: boolean; entries: Array<Entry>}): ServerFrame_Transcript {
        return new ServerFrame_Transcript(
            obj.route,
            obj.reset,
            obj.entries
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Transcript.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Transcript.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Transcript'
    public baboonTypeIdentifier() {
        return ServerFrame_Transcript.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ServerFrame_Transcript.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ServerFrame_Transcript.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ServerFrame_Transcript.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Transcript.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ServerFrame_Transcript_JsonCodec {
        return ServerFrame_Transcript_JsonCodec.instance
    }
    public static binCodec(): ServerFrame_Transcript_UEBACodec {
        return ServerFrame_Transcript_UEBACodec.instance
    }
}

export class ServerFrame_Transcript_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Transcript): unknown {
        if (this !== ServerFrame_Transcript_JsonCodec.lazyInstance.value) {
          return ServerFrame_Transcript_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "route": value.route,
            "reset": value.reset,
            "entries": Array.from(value.entries).map(item => Entry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ServerFrame_Transcript {
        if (this !== ServerFrame_Transcript_JsonCodec .lazyInstance.value) {
            return ServerFrame_Transcript_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ServerFrame_Transcript (
            obj["route"] as string,
            obj["reset"] as boolean,
            (obj["entries"] as unknown[]).map(item => Entry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Transcript_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Transcript_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Transcript'
    public baboonTypeIdentifier() {
        return ServerFrame_Transcript_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Transcript_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Transcript_JsonCodec())
    public static get instance(): ServerFrame_Transcript_JsonCodec {
        return ServerFrame_Transcript_JsonCodec.lazyInstance.value
    }
}

export class ServerFrame_Transcript_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame_Transcript, writer: BaboonBinWriter): void {
        if (this !== ServerFrame_Transcript_UEBACodec.lazyInstance.value) {
            ServerFrame_Transcript_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.route);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.reset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.entries).length);
            for (const item of value.entries) {
                Entry_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeString(writer, value.route);
            BinTools.writeBool(writer, value.reset);
            BinTools.writeI32(writer, Array.from(value.entries).length);
            for (const item of value.entries) {
                Entry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ServerFrame_Transcript {
        if (this !== ServerFrame_Transcript_UEBACodec .lazyInstance.value) {
            return ServerFrame_Transcript_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const route = BinTools.readString(reader);
        const reset = BinTools.readBool(reader);
        const entries = Array.from({ length: BinTools.readCount(reader) }, () => Entry_UEBACodec.instance.decode(ctx, reader));
        return new ServerFrame_Transcript(
            route,
            reset,
            entries,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_Transcript_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_Transcript_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ServerFrame]#Transcript'
    public baboonTypeIdentifier() {
        return ServerFrame_Transcript_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_Transcript_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_Transcript_UEBACodec())
    public static get instance(): ServerFrame_Transcript_UEBACodec {
        return ServerFrame_Transcript_UEBACodec.lazyInstance.value
    }
}


export class ServerFrame_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame): unknown {
        if (this !== ServerFrame_JsonCodec.lazyInstance.value) {
          return ServerFrame_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ServerFrame_Roster) {
                return { "Roster": ServerFrame_Roster_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ServerFrame_Dispatch) {
                return { "Dispatch": ServerFrame_Dispatch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ServerFrame_Reply) {
                return { "Reply": ServerFrame_Reply_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ServerFrame_Transcript) {
                return { "Transcript": ServerFrame_Transcript_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ServerFrame {
        if (this !== ServerFrame_JsonCodec .lazyInstance.value) {
            return ServerFrame_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Roster": return ServerFrame_Roster_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Dispatch": return ServerFrame_Dispatch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Reply": return ServerFrame_Reply_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Transcript": return ServerFrame_Transcript_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonTypeIdentifier() {
        return ServerFrame_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_JsonCodec())
    public static get instance(): ServerFrame_JsonCodec {
        return ServerFrame_JsonCodec.lazyInstance.value
    }
}

export class ServerFrame_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ServerFrame, writer: BaboonBinWriter): void {
        if (this !== ServerFrame_UEBACodec.lazyInstance.value) {
            ServerFrame_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ServerFrame_Roster) {
                BinTools.writeByte(writer, 0);
                ServerFrame_Roster_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ServerFrame_Dispatch) {
                BinTools.writeByte(writer, 1);
                ServerFrame_Dispatch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ServerFrame_Reply) {
                BinTools.writeByte(writer, 2);
                ServerFrame_Reply_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ServerFrame_Transcript) {
                BinTools.writeByte(writer, 3);
                ServerFrame_Transcript_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ServerFrame {
        if (this !== ServerFrame_UEBACodec .lazyInstance.value) {
            return ServerFrame_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ServerFrame_Roster_UEBACodec.instance.decode(ctx, reader)
                case 1: return ServerFrame_Dispatch_UEBACodec.instance.decode(ctx, reader)
                case 2: return ServerFrame_Reply_UEBACodec.instance.decode(ctx, reader)
                case 3: return ServerFrame_Transcript_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ServerFrame_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ServerFrame_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonTypeIdentifier() {
        return ServerFrame_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ServerFrame'
    public baboonAdtTypeIdentifier() {
        return ServerFrame_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ServerFrame_UEBACodec())
    public static get instance(): ServerFrame_UEBACodec {
        return ServerFrame_UEBACodec.lazyInstance.value
    }
}