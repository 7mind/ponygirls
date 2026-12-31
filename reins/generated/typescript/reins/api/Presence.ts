import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Presence implements BaboonGeneratedLatest {
    private readonly _host: string;
    private readonly _user: string;
    private readonly _cwd: string;
    private readonly _projectKey: string;
    private readonly _project: string;
    private readonly _sessionId: string;
    private readonly _name: string;
    private readonly _firstMessage: string;
    private readonly _startedAt: string | undefined;
    private readonly _busy: boolean;
    private readonly _since: string | undefined;
    private readonly _inbox: boolean;
    private readonly _prompts: boolean;
    private readonly _inboxVersion: string;

    constructor(host: string, user: string, cwd: string, projectKey: string, project: string, sessionId: string, name: string, firstMessage: string, startedAt: string | undefined, busy: boolean, since: string | undefined, inbox: boolean, prompts: boolean, inboxVersion: string) {
        this._host = host
        this._user = user
        this._cwd = cwd
        this._projectKey = projectKey
        this._project = project
        this._sessionId = sessionId
        this._name = name
        this._firstMessage = firstMessage
        this._startedAt = startedAt
        this._busy = busy
        this._since = since
        this._inbox = inbox
        this._prompts = prompts
        this._inboxVersion = inboxVersion
    }

    public get host(): string {
        return this._host;
    }
    public get user(): string {
        return this._user;
    }
    public get cwd(): string {
        return this._cwd;
    }
    public get projectKey(): string {
        return this._projectKey;
    }
    public get project(): string {
        return this._project;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get name(): string {
        return this._name;
    }
    public get firstMessage(): string {
        return this._firstMessage;
    }
    public get startedAt(): string | undefined {
        return this._startedAt;
    }
    public get busy(): boolean {
        return this._busy;
    }
    public get since(): string | undefined {
        return this._since;
    }
    public get inbox(): boolean {
        return this._inbox;
    }
    public get prompts(): boolean {
        return this._prompts;
    }
    public get inboxVersion(): string {
        return this._inboxVersion;
    }

    public toJSON(): Record<string, unknown> {
        return {
            host: this._host,
            user: this._user,
            cwd: this._cwd,
            projectKey: this._projectKey,
            project: this._project,
            sessionId: this._sessionId,
            name: this._name,
            firstMessage: this._firstMessage,
            startedAt: this._startedAt !== undefined ? this._startedAt : undefined,
            busy: this._busy,
            since: this._since !== undefined ? this._since : undefined,
            inbox: this._inbox,
            prompts: this._prompts,
            inboxVersion: this._inboxVersion
        };
    }

    public with(overrides: {host?: string; user?: string; cwd?: string; projectKey?: string; project?: string; sessionId?: string; name?: string; firstMessage?: string; startedAt?: string | undefined; busy?: boolean; since?: string | undefined; inbox?: boolean; prompts?: boolean; inboxVersion?: string}): Presence {
        return new Presence(
            'host' in overrides ? overrides.host! : this._host,
            'user' in overrides ? overrides.user! : this._user,
            'cwd' in overrides ? overrides.cwd! : this._cwd,
            'projectKey' in overrides ? overrides.projectKey! : this._projectKey,
            'project' in overrides ? overrides.project! : this._project,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'name' in overrides ? overrides.name! : this._name,
            'firstMessage' in overrides ? overrides.firstMessage! : this._firstMessage,
            'startedAt' in overrides ? overrides.startedAt! : this._startedAt,
            'busy' in overrides ? overrides.busy! : this._busy,
            'since' in overrides ? overrides.since! : this._since,
            'inbox' in overrides ? overrides.inbox! : this._inbox,
            'prompts' in overrides ? overrides.prompts! : this._prompts,
            'inboxVersion' in overrides ? overrides.inboxVersion! : this._inboxVersion
        );
    }

    public static fromPlain(obj: {host: string; user: string; cwd: string; projectKey: string; project: string; sessionId: string; name: string; firstMessage: string; startedAt: string | undefined; busy: boolean; since: string | undefined; inbox: boolean; prompts: boolean; inboxVersion: string}): Presence {
        return new Presence(
            obj.host,
            obj.user,
            obj.cwd,
            obj.projectKey,
            obj.project,
            obj.sessionId,
            obj.name,
            obj.firstMessage,
            obj.startedAt,
            obj.busy,
            obj.since,
            obj.inbox,
            obj.prompts,
            obj.inboxVersion
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Presence.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Presence.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Presence.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Presence.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Presence.BaboonMinReaderVersions
    }
    public static jsonCodec(): Presence_JsonCodec {
        return Presence_JsonCodec.instance
    }
    public static binCodec(): Presence_UEBACodec {
        return Presence_UEBACodec.instance
    }
}

export class Presence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Presence): unknown {
        if (this !== Presence_JsonCodec.lazyInstance.value) {
          return Presence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "host": value.host,
            "user": value.user,
            "cwd": value.cwd,
            "projectKey": value.projectKey,
            "project": value.project,
            "sessionId": value.sessionId,
            "name": value.name,
            "firstMessage": value.firstMessage,
            "startedAt": value.startedAt === undefined ? null : value.startedAt,
            "busy": value.busy,
            "since": value.since === undefined ? null : value.since,
            "inbox": value.inbox,
            "prompts": value.prompts,
            "inboxVersion": value.inboxVersion,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Presence {
        if (this !== Presence_JsonCodec .lazyInstance.value) {
            return Presence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Presence (
            obj["host"] as string,
            obj["user"] as string,
            obj["cwd"] as string,
            obj["projectKey"] as string,
            obj["project"] as string,
            obj["sessionId"] as string,
            obj["name"] as string,
            obj["firstMessage"] as string,
            obj["startedAt"] === undefined || obj["startedAt"] === null ? undefined : obj["startedAt"] === undefined || obj["startedAt"] === null ? undefined : obj["startedAt"] as string,
            obj["busy"] as boolean,
            obj["since"] === undefined || obj["since"] === null ? undefined : obj["since"] === undefined || obj["since"] === null ? undefined : obj["since"] as string,
            obj["inbox"] as boolean,
            obj["prompts"] as boolean,
            obj["inboxVersion"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Presence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Presence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Presence_JsonCodec())
    public static get instance(): Presence_JsonCodec {
        return Presence_JsonCodec.lazyInstance.value
    }
}

export class Presence_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Presence, writer: BaboonBinWriter): void {
        if (this !== Presence_UEBACodec.lazyInstance.value) {
            Presence_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.host);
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
                BinTools.writeString(buffer, value.user);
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
                BinTools.writeString(buffer, value.cwd);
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
                BinTools.writeString(buffer, value.projectKey);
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
                BinTools.writeString(buffer, value.project);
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
                BinTools.writeString(buffer, value.sessionId);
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
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeString(buffer, value.firstMessage);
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
                if (value.startedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.startedAt);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.busy);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.since === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.since);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.inbox);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.prompts);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.inboxVersion);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.host);
            BinTools.writeString(writer, value.user);
            BinTools.writeString(writer, value.cwd);
            BinTools.writeString(writer, value.projectKey);
            BinTools.writeString(writer, value.project);
            BinTools.writeString(writer, value.sessionId);
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.firstMessage);
            if (value.startedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.startedAt);
            }
            BinTools.writeBool(writer, value.busy);
            if (value.since === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.since);
            }
            BinTools.writeBool(writer, value.inbox);
            BinTools.writeBool(writer, value.prompts);
            BinTools.writeString(writer, value.inboxVersion);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Presence {
        if (this !== Presence_UEBACodec .lazyInstance.value) {
            return Presence_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 11);
        if (ctx.useIndices && indexCount !== 11) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const host = BinTools.readString(reader);
        const user = BinTools.readString(reader);
        const cwd = BinTools.readString(reader);
        const projectKey = BinTools.readString(reader);
        const project = BinTools.readString(reader);
        const sessionId = BinTools.readString(reader);
        const name = BinTools.readString(reader);
        const firstMessage = BinTools.readString(reader);
        const startedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const busy = BinTools.readBool(reader);
        const since = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const inbox = BinTools.readBool(reader);
        const prompts = BinTools.readBool(reader);
        const inboxVersion = BinTools.readString(reader);
        return new Presence(
            host,
            user,
            cwd,
            projectKey,
            project,
            sessionId,
            name,
            firstMessage,
            startedAt,
            busy,
            since,
            inbox,
            prompts,
            inboxVersion,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Presence_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Presence_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Presence_UEBACodec())
    public static get instance(): Presence_UEBACodec {
        return Presence_UEBACodec.lazyInstance.value
    }
}