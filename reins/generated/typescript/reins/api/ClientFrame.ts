import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Command, Command_JsonCodec, Command_UEBACodec} from './Command.js'
import {Entry, Entry_JsonCodec, Entry_UEBACodec} from './Entry.js'
import {Presence, Presence_JsonCodec, Presence_UEBACodec} from './Presence.js'
import {Result, Result_JsonCodec, Result_UEBACodec} from './Result.js'
import {Target, Target_JsonCodec, Target_UEBACodec} from './Target.js'

export type ClientFrame = ClientFrame_Publish | ClientFrame_Finish | ClientFrame_Call | ClientFrame_Transcript | ClientFrame_Watch

export const ClientFrame = {
    BaboonDomainVersion: '0.1.0',
    BaboonDomainIdentifier: 'reins.api',
    BaboonTypeIdentifier: 'reins.api/:#ClientFrame',
    BaboonSameInVersions: ["0.1.0"],
    BaboonForwardReadable: { "0.1.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'reins.api/:#ClientFrame',
    jsonCodec(): ClientFrame_JsonCodec {
        return ClientFrame_JsonCodec.instance
    },
    binCodec(): ClientFrame_UEBACodec {
        return ClientFrame_UEBACodec.instance
    }
} as const

export class ClientFrame_Publish implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ClientFrame]#Publish' as const;
    private readonly _presence: Presence;

    constructor(presence: Presence) {
        this._presence = presence
    }

    public get presence(): Presence {
        return this._presence;
    }

    public toJSON(): Record<string, unknown> {
        return {
            presence: this._presence
        };
    }

    public with(overrides: {presence?: Presence}): ClientFrame_Publish {
        return new ClientFrame_Publish(
            'presence' in overrides ? overrides.presence! : this._presence
        );
    }

    public static fromPlain(obj: {presence: Presence}): ClientFrame_Publish {
        return new ClientFrame_Publish(
            obj.presence
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Publish.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Publish.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Publish'
    public baboonTypeIdentifier() {
        return ClientFrame_Publish.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ClientFrame_Publish.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ClientFrame_Publish.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ClientFrame_Publish.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Publish.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ClientFrame_Publish_JsonCodec {
        return ClientFrame_Publish_JsonCodec.instance
    }
    public static binCodec(): ClientFrame_Publish_UEBACodec {
        return ClientFrame_Publish_UEBACodec.instance
    }
}

export class ClientFrame_Publish_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Publish): unknown {
        if (this !== ClientFrame_Publish_JsonCodec.lazyInstance.value) {
          return ClientFrame_Publish_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "presence": Presence_JsonCodec.instance.encode(BaboonCodecContext.Default, value.presence),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ClientFrame_Publish {
        if (this !== ClientFrame_Publish_JsonCodec .lazyInstance.value) {
            return ClientFrame_Publish_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ClientFrame_Publish (
            Presence_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["presence"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Publish_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Publish_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Publish'
    public baboonTypeIdentifier() {
        return ClientFrame_Publish_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Publish_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Publish_JsonCodec())
    public static get instance(): ClientFrame_Publish_JsonCodec {
        return ClientFrame_Publish_JsonCodec.lazyInstance.value
    }
}

export class ClientFrame_Publish_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Publish, writer: BaboonBinWriter): void {
        if (this !== ClientFrame_Publish_UEBACodec.lazyInstance.value) {
            ClientFrame_Publish_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Presence_UEBACodec.instance.encode(ctx, value.presence, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Presence_UEBACodec.instance.encode(ctx, value.presence, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ClientFrame_Publish {
        if (this !== ClientFrame_Publish_UEBACodec .lazyInstance.value) {
            return ClientFrame_Publish_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const presence = Presence_UEBACodec.instance.decode(ctx, reader);
        return new ClientFrame_Publish(
            presence,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Publish_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Publish_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Publish'
    public baboonTypeIdentifier() {
        return ClientFrame_Publish_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Publish_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Publish_UEBACodec())
    public static get instance(): ClientFrame_Publish_UEBACodec {
        return ClientFrame_Publish_UEBACodec.lazyInstance.value
    }
}

export class ClientFrame_Finish implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ClientFrame]#Finish' as const;
    private readonly _ticket: string;
    private readonly _result: Result;

    constructor(ticket: string, result: Result) {
        this._ticket = ticket
        this._result = result
    }

    public get ticket(): string {
        return this._ticket;
    }
    public get result(): Result {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ticket: this._ticket,
            result: this._result
        };
    }

    public with(overrides: {ticket?: string; result?: Result}): ClientFrame_Finish {
        return new ClientFrame_Finish(
            'ticket' in overrides ? overrides.ticket! : this._ticket,
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {ticket: string; result: Result}): ClientFrame_Finish {
        return new ClientFrame_Finish(
            obj.ticket,
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Finish.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Finish.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Finish'
    public baboonTypeIdentifier() {
        return ClientFrame_Finish.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ClientFrame_Finish.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ClientFrame_Finish.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ClientFrame_Finish.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Finish.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ClientFrame_Finish_JsonCodec {
        return ClientFrame_Finish_JsonCodec.instance
    }
    public static binCodec(): ClientFrame_Finish_UEBACodec {
        return ClientFrame_Finish_UEBACodec.instance
    }
}

export class ClientFrame_Finish_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Finish): unknown {
        if (this !== ClientFrame_Finish_JsonCodec.lazyInstance.value) {
          return ClientFrame_Finish_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ticket": value.ticket,
            "result": Result_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ClientFrame_Finish {
        if (this !== ClientFrame_Finish_JsonCodec .lazyInstance.value) {
            return ClientFrame_Finish_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ClientFrame_Finish (
            obj["ticket"] as string,
            Result_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Finish_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Finish_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Finish'
    public baboonTypeIdentifier() {
        return ClientFrame_Finish_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Finish_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Finish_JsonCodec())
    public static get instance(): ClientFrame_Finish_JsonCodec {
        return ClientFrame_Finish_JsonCodec.lazyInstance.value
    }
}

export class ClientFrame_Finish_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Finish, writer: BaboonBinWriter): void {
        if (this !== ClientFrame_Finish_UEBACodec.lazyInstance.value) {
            ClientFrame_Finish_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
            BinTools.writeString(writer, value.ticket);
            Result_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ClientFrame_Finish {
        if (this !== ClientFrame_Finish_UEBACodec .lazyInstance.value) {
            return ClientFrame_Finish_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ticket = BinTools.readString(reader);
        const result = Result_UEBACodec.instance.decode(ctx, reader);
        return new ClientFrame_Finish(
            ticket,
            result,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Finish_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Finish_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Finish'
    public baboonTypeIdentifier() {
        return ClientFrame_Finish_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Finish_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Finish_UEBACodec())
    public static get instance(): ClientFrame_Finish_UEBACodec {
        return ClientFrame_Finish_UEBACodec.lazyInstance.value
    }
}

export class ClientFrame_Call implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ClientFrame]#Call' as const;
    private readonly _id: number;
    private readonly _target: Target;
    private readonly _command: Command;

    constructor(id: number, target: Target, command: Command) {
        this._id = id
        this._target = target
        this._command = command
    }

    public get id(): number {
        return this._id;
    }
    public get target(): Target {
        return this._target;
    }
    public get command(): Command {
        return this._command;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            target: this._target,
            command: this._command
        };
    }

    public with(overrides: {id?: number; target?: Target; command?: Command}): ClientFrame_Call {
        return new ClientFrame_Call(
            'id' in overrides ? overrides.id! : this._id,
            'target' in overrides ? overrides.target! : this._target,
            'command' in overrides ? overrides.command! : this._command
        );
    }

    public static fromPlain(obj: {id: number; target: Target; command: Command}): ClientFrame_Call {
        return new ClientFrame_Call(
            obj.id,
            obj.target,
            obj.command
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Call.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Call.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Call'
    public baboonTypeIdentifier() {
        return ClientFrame_Call.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ClientFrame_Call.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ClientFrame_Call.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ClientFrame_Call.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Call.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ClientFrame_Call_JsonCodec {
        return ClientFrame_Call_JsonCodec.instance
    }
    public static binCodec(): ClientFrame_Call_UEBACodec {
        return ClientFrame_Call_UEBACodec.instance
    }
}

export class ClientFrame_Call_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Call): unknown {
        if (this !== ClientFrame_Call_JsonCodec.lazyInstance.value) {
          return ClientFrame_Call_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "target": Target_JsonCodec.instance.encode(BaboonCodecContext.Default, value.target),
            "command": Command_JsonCodec.instance.encode(BaboonCodecContext.Default, value.command),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ClientFrame_Call {
        if (this !== ClientFrame_Call_JsonCodec .lazyInstance.value) {
            return ClientFrame_Call_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ClientFrame_Call (
            BaboonJsonDecode.i32(obj["id"]),
            Target_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["target"]),
            Command_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["command"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Call_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Call_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Call'
    public baboonTypeIdentifier() {
        return ClientFrame_Call_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Call_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Call_JsonCodec())
    public static get instance(): ClientFrame_Call_JsonCodec {
        return ClientFrame_Call_JsonCodec.lazyInstance.value
    }
}

export class ClientFrame_Call_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Call, writer: BaboonBinWriter): void {
        if (this !== ClientFrame_Call_UEBACodec.lazyInstance.value) {
            ClientFrame_Call_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                Target_UEBACodec.instance.encode(ctx, value.target, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 2)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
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
            BinTools.writeI32(writer, value.id);
            Target_UEBACodec.instance.encode(ctx, value.target, writer);
            Command_UEBACodec.instance.encode(ctx, value.command, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ClientFrame_Call {
        if (this !== ClientFrame_Call_UEBACodec .lazyInstance.value) {
            return ClientFrame_Call_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readI32(reader);
        const target = Target_UEBACodec.instance.decode(ctx, reader);
        const command = Command_UEBACodec.instance.decode(ctx, reader);
        return new ClientFrame_Call(
            id,
            target,
            command,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Call_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Call_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Call'
    public baboonTypeIdentifier() {
        return ClientFrame_Call_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Call_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Call_UEBACodec())
    public static get instance(): ClientFrame_Call_UEBACodec {
        return ClientFrame_Call_UEBACodec.lazyInstance.value
    }
}

export class ClientFrame_Transcript implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ClientFrame]#Transcript' as const;
    private readonly _reset: boolean;
    private readonly _entries: Array<Entry>;

    constructor(reset: boolean, entries: Array<Entry>) {
        this._reset = reset
        this._entries = entries
    }

    public get reset(): boolean {
        return this._reset;
    }
    public get entries(): Array<Entry> {
        return this._entries;
    }

    public toJSON(): Record<string, unknown> {
        return {
            reset: this._reset,
            entries: this._entries
        };
    }

    public with(overrides: {reset?: boolean; entries?: Array<Entry>}): ClientFrame_Transcript {
        return new ClientFrame_Transcript(
            'reset' in overrides ? overrides.reset! : this._reset,
            'entries' in overrides ? overrides.entries! : this._entries
        );
    }

    public static fromPlain(obj: {reset: boolean; entries: Array<Entry>}): ClientFrame_Transcript {
        return new ClientFrame_Transcript(
            obj.reset,
            obj.entries
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Transcript.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Transcript.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Transcript'
    public baboonTypeIdentifier() {
        return ClientFrame_Transcript.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ClientFrame_Transcript.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ClientFrame_Transcript.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ClientFrame_Transcript.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Transcript.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ClientFrame_Transcript_JsonCodec {
        return ClientFrame_Transcript_JsonCodec.instance
    }
    public static binCodec(): ClientFrame_Transcript_UEBACodec {
        return ClientFrame_Transcript_UEBACodec.instance
    }
}

export class ClientFrame_Transcript_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Transcript): unknown {
        if (this !== ClientFrame_Transcript_JsonCodec.lazyInstance.value) {
          return ClientFrame_Transcript_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "reset": value.reset,
            "entries": Array.from(value.entries).map(item => Entry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ClientFrame_Transcript {
        if (this !== ClientFrame_Transcript_JsonCodec .lazyInstance.value) {
            return ClientFrame_Transcript_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ClientFrame_Transcript (
            obj["reset"] as boolean,
            (obj["entries"] as unknown[]).map(item => Entry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Transcript_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Transcript_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Transcript'
    public baboonTypeIdentifier() {
        return ClientFrame_Transcript_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Transcript_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Transcript_JsonCodec())
    public static get instance(): ClientFrame_Transcript_JsonCodec {
        return ClientFrame_Transcript_JsonCodec.lazyInstance.value
    }
}

export class ClientFrame_Transcript_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Transcript, writer: BaboonBinWriter): void {
        if (this !== ClientFrame_Transcript_UEBACodec.lazyInstance.value) {
            ClientFrame_Transcript_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
            BinTools.writeBool(writer, value.reset);
            BinTools.writeI32(writer, Array.from(value.entries).length);
            for (const item of value.entries) {
                Entry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ClientFrame_Transcript {
        if (this !== ClientFrame_Transcript_UEBACodec .lazyInstance.value) {
            return ClientFrame_Transcript_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const reset = BinTools.readBool(reader);
        const entries = Array.from({ length: BinTools.readCount(reader) }, () => Entry_UEBACodec.instance.decode(ctx, reader));
        return new ClientFrame_Transcript(
            reset,
            entries,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Transcript_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Transcript_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Transcript'
    public baboonTypeIdentifier() {
        return ClientFrame_Transcript_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Transcript_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Transcript_UEBACodec())
    public static get instance(): ClientFrame_Transcript_UEBACodec {
        return ClientFrame_Transcript_UEBACodec.lazyInstance.value
    }
}

export class ClientFrame_Watch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'reins.api/[reins.api/:#ClientFrame]#Watch' as const;
    private readonly _route: string | undefined;

    constructor(route: string | undefined) {
        this._route = route
    }

    public get route(): string | undefined {
        return this._route;
    }

    public toJSON(): Record<string, unknown> {
        return {
            route: this._route !== undefined ? this._route : undefined
        };
    }

    public with(overrides: {route?: string | undefined}): ClientFrame_Watch {
        return new ClientFrame_Watch(
            'route' in overrides ? overrides.route! : this._route
        );
    }

    public static fromPlain(obj: {route: string | undefined}): ClientFrame_Watch {
        return new ClientFrame_Watch(
            obj.route
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Watch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Watch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Watch'
    public baboonTypeIdentifier() {
        return ClientFrame_Watch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ClientFrame_Watch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ClientFrame_Watch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ClientFrame_Watch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Watch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): ClientFrame_Watch_JsonCodec {
        return ClientFrame_Watch_JsonCodec.instance
    }
    public static binCodec(): ClientFrame_Watch_UEBACodec {
        return ClientFrame_Watch_UEBACodec.instance
    }
}

export class ClientFrame_Watch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Watch): unknown {
        if (this !== ClientFrame_Watch_JsonCodec.lazyInstance.value) {
          return ClientFrame_Watch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "route": value.route === undefined ? null : value.route,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ClientFrame_Watch {
        if (this !== ClientFrame_Watch_JsonCodec .lazyInstance.value) {
            return ClientFrame_Watch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ClientFrame_Watch (
            obj["route"] === undefined || obj["route"] === null ? undefined : obj["route"] === undefined || obj["route"] === null ? undefined : obj["route"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Watch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Watch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Watch'
    public baboonTypeIdentifier() {
        return ClientFrame_Watch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Watch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Watch_JsonCodec())
    public static get instance(): ClientFrame_Watch_JsonCodec {
        return ClientFrame_Watch_JsonCodec.lazyInstance.value
    }
}

export class ClientFrame_Watch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame_Watch, writer: BaboonBinWriter): void {
        if (this !== ClientFrame_Watch_UEBACodec.lazyInstance.value) {
            ClientFrame_Watch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.route === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.route);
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
            if (value.route === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.route);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ClientFrame_Watch {
        if (this !== ClientFrame_Watch_UEBACodec .lazyInstance.value) {
            return ClientFrame_Watch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const route = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new ClientFrame_Watch(
            route,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_Watch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_Watch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/[reins.api/:#ClientFrame]#Watch'
    public baboonTypeIdentifier() {
        return ClientFrame_Watch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_Watch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_Watch_UEBACodec())
    public static get instance(): ClientFrame_Watch_UEBACodec {
        return ClientFrame_Watch_UEBACodec.lazyInstance.value
    }
}


export class ClientFrame_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame): unknown {
        if (this !== ClientFrame_JsonCodec.lazyInstance.value) {
          return ClientFrame_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof ClientFrame_Publish) {
                return { "Publish": ClientFrame_Publish_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ClientFrame_Finish) {
                return { "Finish": ClientFrame_Finish_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ClientFrame_Call) {
                return { "Call": ClientFrame_Call_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ClientFrame_Transcript) {
                return { "Transcript": ClientFrame_Transcript_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof ClientFrame_Watch) {
                return { "Watch": ClientFrame_Watch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ClientFrame {
        if (this !== ClientFrame_JsonCodec .lazyInstance.value) {
            return ClientFrame_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Publish": return ClientFrame_Publish_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Finish": return ClientFrame_Finish_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Call": return ClientFrame_Call_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Transcript": return ClientFrame_Transcript_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Watch": return ClientFrame_Watch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonTypeIdentifier() {
        return ClientFrame_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_JsonCodec())
    public static get instance(): ClientFrame_JsonCodec {
        return ClientFrame_JsonCodec.lazyInstance.value
    }
}

export class ClientFrame_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ClientFrame, writer: BaboonBinWriter): void {
        if (this !== ClientFrame_UEBACodec.lazyInstance.value) {
            ClientFrame_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof ClientFrame_Publish) {
                BinTools.writeByte(writer, 0);
                ClientFrame_Publish_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ClientFrame_Finish) {
                BinTools.writeByte(writer, 1);
                ClientFrame_Finish_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ClientFrame_Call) {
                BinTools.writeByte(writer, 2);
                ClientFrame_Call_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ClientFrame_Transcript) {
                BinTools.writeByte(writer, 3);
                ClientFrame_Transcript_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof ClientFrame_Watch) {
                BinTools.writeByte(writer, 4);
                ClientFrame_Watch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ClientFrame {
        if (this !== ClientFrame_UEBACodec .lazyInstance.value) {
            return ClientFrame_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return ClientFrame_Publish_UEBACodec.instance.decode(ctx, reader)
                case 1: return ClientFrame_Finish_UEBACodec.instance.decode(ctx, reader)
                case 2: return ClientFrame_Call_UEBACodec.instance.decode(ctx, reader)
                case 3: return ClientFrame_Transcript_UEBACodec.instance.decode(ctx, reader)
                case 4: return ClientFrame_Watch_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ClientFrame_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ClientFrame_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonTypeIdentifier() {
        return ClientFrame_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'reins.api/:#ClientFrame'
    public baboonAdtTypeIdentifier() {
        return ClientFrame_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ClientFrame_UEBACodec())
    public static get instance(): ClientFrame_UEBACodec {
        return ClientFrame_UEBACodec.lazyInstance.value
    }
}